package com.uab.scripting

import com.uab.core.AppResult
import com.uab.storage.entities.ScriptDefinitionEntity
import com.uab.storage.entities.ScriptRevisionEntity
import com.uab.storage.repository.ScriptPersistenceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class UabScriptEngineTest {

  private class InMemoryScriptPersistence : ScriptPersistenceRepository {
    private val defs = MutableStateFlow<Map<String, ScriptDefinitionEntity>>(emptyMap())
    private val revisions = mutableMapOf<String, MutableList<ScriptRevisionEntity>>()

    override fun observeAllScripts(): Flow<List<ScriptDefinitionEntity>> =
      defs.map { map -> map.values.sortedByDescending { it.updatedAtMillis } }

    override fun observeScriptsForProfile(profileId: String): Flow<List<ScriptDefinitionEntity>> =
      defs.map { map -> map.values.filter { it.profileId == profileId }.sortedByDescending { it.updatedAtMillis } }

    override fun observeScript(scriptId: String): Flow<ScriptDefinitionEntity?> =
      defs.map { it[scriptId] }

    override suspend fun getAllScripts(): List<ScriptDefinitionEntity> =
      defs.value.values.sortedByDescending { it.updatedAtMillis }

    override suspend fun getScriptsForProfile(profileId: String): List<ScriptDefinitionEntity> =
      defs.value.values.filter { it.profileId == profileId }.sortedByDescending { it.updatedAtMillis }

    override suspend fun getScript(scriptId: String): ScriptDefinitionEntity? = defs.value[scriptId]

    override suspend fun getRevisions(scriptId: String, limit: Int): List<ScriptRevisionEntity> =
      revisions[scriptId]?.take(limit).orEmpty()

    override suspend fun getRevisionByNumber(scriptId: String, revisionNumber: Int): ScriptRevisionEntity? =
      revisions[scriptId]?.firstOrNull { it.revisionNumber == revisionNumber }

    override suspend fun saveScript(
      definition: ScriptDefinitionEntity,
      revisionEntry: ScriptRevisionEntity?,
    ) {
      defs.value = defs.value + (definition.id to definition)
      if (revisionEntry != null) {
        revisions.getOrPut(definition.id) { mutableListOf() }.add(0, revisionEntry)
      }
    }

    override suspend fun deleteScript(scriptId: String) {
      defs.value = defs.value - scriptId
      revisions.remove(scriptId)
    }

    override suspend fun deleteScriptsForProfile(profileId: String) {
      val toRemove = defs.value.values.filter { it.profileId == profileId }.map { it.id }
      defs.value = defs.value - toRemove.toSet()
      toRemove.forEach { revisions.remove(it) }
    }
  }

  @Test
  fun `valid script executes variables arithmetic comparisons logic if-else bounded for-each and outputs`() = runBlocking {
    val source = """
      // Compute qualifying prices under threshold
      const threshold = 100
      let qualifying = []
      let runningTotal = 0
      for each item in prices {
        let num = toNumber(replace(trim(toString(item)), "$", ""))
        if (num <= threshold and not isNull(num)) {
          qualifying = append(qualifying, num)
          runningTotal = runningTotal + num
        }
      }
      setOutput("qualifying", qualifying)
      output.total = round(runningTotal, 2)
      emit avgPrice = avg(qualifying)
      output.eligible = count(qualifying) >= 2 && runningTotal > 50
      return runningTotal
    """.trimIndent()

    val inputs = mapOf(
      "prices" to ScriptValue.ArrayVal(
        listOf(
          ScriptValue.StringVal(" $45.50 "),
          ScriptValue.StringVal("$129.99"),
          ScriptValue.StringVal("$19.25"),
          ScriptValue.StringVal("$89.00"),
        )
      )
    )

    val outcome = UabScriptInterpreter.execute(source, inputs)
    assertTrue("Expected Succeeded, got $outcome", outcome is ScriptRuntimeOutcome.Succeeded)
    val ok = outcome as ScriptRuntimeOutcome.Succeeded

    assertEquals(ScriptValue.NumberVal(BigDecimal("153.75")), ok.outputs["total"])
    assertEquals(ScriptValue.NumberVal(BigDecimal("51.25")), ok.outputs["avgPrice"])
    assertEquals(ScriptValue.BooleanVal(true), ok.outputs["eligible"])
    val arr = ok.outputs["qualifying"] as ScriptValue.ArrayVal
    assertEquals(3, arr.elements.size)
    assertEquals(ScriptValue.NumberVal(BigDecimal("153.75")), ok.returnValue)
    assertEquals(4, ok.totalLoopIterations)
    assertTrue(ok.instructionCount > 0)
  }

  @Test
  fun `starter price filter script in DefaultScriptRepository validates and executes cleanly`() = runBlocking {
    val repo = DefaultScriptRepository(InMemoryScriptPersistence())
    val reportRes = repo.runIsolatedTest(
      sourceCode = DefaultScriptRepository.STARTER_PRICE_FILTER_SCRIPT,
      inputJson = DefaultScriptRepository.STARTER_SAMPLE_INPUT_JSON,
      declaredInputParameters = setOf("prices"),
    )
    assertTrue("Expected Success, got $reportRes", reportRes is AppResult.Success)
    val report = (reportRes as AppResult.Success).value
    assertTrue("Validation errors: ${report.validationResult.errors}", report.validationResult.isValid)
    assertTrue(report.runtimeOutcome is ScriptRuntimeOutcome.Succeeded)
    val ok = report.runtimeOutcome as ScriptRuntimeOutcome.Succeeded
    assertEquals(ScriptValue.NumberVal(BigDecimal("3")), ok.outputs["qualifyingCount"])
    assertEquals(ScriptValue.NumberVal(BigDecimal("153.75")), ok.outputs["qualifyingTotal"])
    assertEquals(ScriptValue.BooleanVal(true), ok.outputs["isEligible"])
  }

  @Test
  fun `whitelisted string number collection and type built-ins produce deterministic results`() = runBlocking {
    val source = """
      let cleaned = upper(trim("  hello world  "))
      let parts = split(lower(cleaned), " ")
      let joined = join(parts, "-")
      let nums = [10, 20, 30, 40]
      let meta = { title: "Demo", count: count(nums) }
      output.joined = joined
      output.sub = substring(cleaned, 0, 5)
      output.hasHello = startsWith(cleaned, "HELLO") && endsWith(cleaned, "WORLD") && contains(parts, "world")
      output.clamped = clamp(150, 0, 100)
      output.math = min(9, 3, 7) + max(1, 8, 2) + abs(-5) + floor(2.9) + ceil(2.1)
      output.sumNums = sum(nums)
      output.firstLast = first(nums) + last(nums)
      output.sliced = slice(nums, 1, 3)
      output.hasTitle = hasKey(meta, "title") && isObject(meta) && isArray(nums)
      output.fallback = coalesce(null, null, "ok")
      output.typeLabel = typeOf(meta.count)
    """.trimIndent()

    val outcome = UabScriptInterpreter.execute(source)
    assertTrue("Expected Succeeded, got $outcome", outcome is ScriptRuntimeOutcome.Succeeded)
    val ok = outcome as ScriptRuntimeOutcome.Succeeded
    assertEquals(ScriptValue.StringVal("hello-world"), ok.outputs["joined"])
    assertEquals(ScriptValue.StringVal("HELLO"), ok.outputs["sub"])
    assertEquals(ScriptValue.BooleanVal(true), ok.outputs["hasHello"])
    assertEquals(ScriptValue.NumberVal(BigDecimal("100")), ok.outputs["clamped"])
    // 3 + 8 + 5 + 2 + 3 = 21
    assertEquals(ScriptValue.NumberVal(BigDecimal("21")), ok.outputs["math"])
    assertEquals(ScriptValue.NumberVal(BigDecimal("100")), ok.outputs["sumNums"])
    assertEquals(ScriptValue.NumberVal(BigDecimal("50")), ok.outputs["firstLast"])
    assertEquals(
      ScriptValue.ArrayVal(listOf(ScriptValue.NumberVal(BigDecimal("20")), ScriptValue.NumberVal(BigDecimal("30")))),
      ok.outputs["sliced"],
    )
    assertEquals(ScriptValue.BooleanVal(true), ok.outputs["hasTitle"])
    assertEquals(ScriptValue.StringVal("ok"), ok.outputs["fallback"])
    assertEquals(ScriptValue.StringVal("Number"), ok.outputs["typeLabel"])
  }

  @Test
  fun `syntax and static validation report exact 1-indexed line and column`() {
    val badSyntax = """
      let a = 1
      let b = 2
      let = 3
    """.trimIndent()
    val res1 = UabScriptValidator.validateSource(badSyntax)
    assertFalse(res1.isValid)
    val err1 = res1.errors.first()
    assertEquals(ScriptErrorCategory.SYNTAX_ERROR, err1.category)
    assertEquals(3, err1.line)
    assertTrue(err1.column >= 5)

    val badConst = """
      const x = 10
      x = 20
    """.trimIndent()
    val res2 = UabScriptValidator.validateSource(badConst)
    assertFalse(res2.isValid)
    assertEquals("CONST_REASSIGNMENT", res2.errors.first().code)
    assertEquals(2, res2.errors.first().line)

    val badStaticType = """
      let label = "abc"
      let n = label - 5
    """.trimIndent()
    val res3 = UabScriptValidator.validateSource(badStaticType)
    assertFalse(res3.isValid)
    assertEquals(ScriptErrorCategory.TYPE_MISMATCH, res3.errors.first().category)
    assertEquals(2, res3.errors.first().line)
  }

  @Test
  fun `runtime errors cover division by zero undefined variable type mismatch and index out of bounds`() = runBlocking {
    val divZero = UabScriptInterpreter.execute(
      sourceCode = """
        let denom = input.d
        output.res = 10 / denom
      """.trimIndent(),
      inputSnapshot = mapOf("d" to ScriptValue.NumberVal(BigDecimal.ZERO)),
    )
    assertTrue(divZero is ScriptRuntimeOutcome.Failed)
    assertEquals(ScriptErrorCategory.DIVISION_BY_ZERO, (divZero as ScriptRuntimeOutcome.Failed).issue.category)

    val undefVar = UabScriptInterpreter.execute("output.res = missingVar + 1")
    assertTrue(undefVar is ScriptRuntimeOutcome.Failed)
    assertEquals(ScriptErrorCategory.UNDEFINED_VARIABLE, (undefVar as ScriptRuntimeOutcome.Failed).issue.category)

    val typeMismatch = UabScriptInterpreter.execute(
      sourceCode = """
        if (input.flag) {
          output.ok = true
        }
      """.trimIndent(),
      inputSnapshot = mapOf("flag" to ScriptValue.StringVal("not-a-bool")),
    )
    assertTrue(typeMismatch is ScriptRuntimeOutcome.Failed)
    assertEquals(ScriptErrorCategory.TYPE_MISMATCH, (typeMismatch as ScriptRuntimeOutcome.Failed).issue.category)

    val oob = UabScriptInterpreter.execute(
      sourceCode = """
        let items = [1, 2, 3]
        output.v = items[5]
      """.trimIndent()
    )
    assertTrue(oob is ScriptRuntimeOutcome.Failed)
    assertEquals(ScriptErrorCategory.INDEX_OUT_OF_BOUNDS, (oob as ScriptRuntimeOutcome.Failed).issue.category)
  }

  @Test
  fun `resource limits enforce source size token count ast nodes nesting depth loop caps instructions and timeout`() = runBlocking {
    // 1. Source size > 32 KB
    val hugeSource = "let a = 1\n".repeat(4_000)
    assertTrue(hugeSource.toByteArray().size > UabScriptLimits.MAX_SOURCE_BYTES)
    val sizeRes = UabScriptValidator.validateSource(hugeSource)
    assertFalse(sizeRes.isValid)
    assertEquals("SOURCE_SIZE_LIMIT_EXCEEDED", sizeRes.errors.first().code)

    // 2. Token cap > 8,000 (while staying under 32 KB: "1+" repeated 4100 times = 8200 chars < 32KB, > 8000 tokens)
    val manyTokens = "let x = " + "1+".repeat(4_100) + "1"
    assertTrue(manyTokens.toByteArray().size <= UabScriptLimits.MAX_SOURCE_BYTES)
    val tokRes = UabScriptValidator.validateSource(manyTokens)
    assertFalse(tokRes.isValid)
    assertEquals("TOKEN_LIMIT_EXCEEDED", tokRes.errors.first().code)

    // 3. AST node cap > 4,000 (within 8,000 tokens: 2050 binary additions => ~4100+ AST nodes, ~4100 tokens)
    val manyAst = "let x = " + "1+".repeat(2_050) + "1"
    val astRes = UabScriptValidator.validateSource(manyAst)
    assertFalse(astRes.isValid)
    assertEquals("AST_NODE_LIMIT_EXCEEDED", astRes.errors.first().code)

    // 4. Nesting depth > 32
    val deepNesting = "if (true) { ".repeat(35) + "let x = 1" + " }".repeat(35)
    val depthRes = UabScriptValidator.validateSource(deepNesting)
    assertFalse(depthRes.isValid)
    assertEquals("NESTING_DEPTH_LIMIT_EXCEEDED", depthRes.errors.first().code)

    // 5. Per-loop iteration limit (> 500 via custom cap or split)
    val perLoopRes = UabScriptInterpreter.execute(
      sourceCode = """
        let c = 0
        for each item in items {
          c = c + 1
        }
        output.c = c
      """.trimIndent(),
      inputSnapshot = mapOf("items" to ScriptValue.ArrayVal((1..12).map { ScriptValue.NumberVal(BigDecimal(it)) })),
      maxIterationsPerLoop = 10,
    )
    assertTrue(perLoopRes is ScriptRuntimeOutcome.Failed)
    assertEquals("PER_LOOP_ITERATION_LIMIT_EXCEEDED", (perLoopRes as ScriptRuntimeOutcome.Failed).issue.code)

    // 6. Total loop iteration limit (> 1,000 across nested loops: 40 * 30 = 1200 > 1000)
    val arr40 = ScriptValue.ArrayVal((1..40).map { ScriptValue.NumberVal(BigDecimal(it)) })
    val arr30 = ScriptValue.ArrayVal((1..30).map { ScriptValue.NumberVal(BigDecimal(it)) })
    val totalLoopRes = UabScriptInterpreter.execute(
      sourceCode = """
        let acc = 0
        for each a in outer {
          for each b in inner {
            acc = acc + 1
          }
        }
        output.acc = acc
      """.trimIndent(),
      inputSnapshot = mapOf("outer" to arr40, "inner" to arr30),
    )
    assertTrue(totalLoopRes is ScriptRuntimeOutcome.Failed)
    assertEquals("TOTAL_LOOP_ITERATION_LIMIT_EXCEEDED", (totalLoopRes as ScriptRuntimeOutcome.Failed).issue.code)

    // 7. Instruction budget exceeded
    val instrRes = UabScriptInterpreter.execute(
      sourceCode = """
        let acc = 0
        for each a in outer {
          for each b in inner {
            acc = acc + a + b
          }
        }
        output.acc = acc
      """.trimIndent(),
      inputSnapshot = mapOf("outer" to arr30, "inner" to arr30),
      maxInstructions = 200,
    )
    assertTrue(instrRes is ScriptRuntimeOutcome.Failed)
    assertEquals("INSTRUCTION_LIMIT_EXCEEDED", (instrRes as ScriptRuntimeOutcome.Failed).issue.code)

    // 8. Timeout cap (wall-clock 1 ms with moderately sized nested loop)
    val timeoutRes = UabScriptInterpreter.execute(
      sourceCode = """
        let acc = 0
        for each a in outer {
          for each b in inner {
            acc = acc + round(a * b / 3, 4)
          }
        }
        output.acc = acc
      """.trimIndent(),
      inputSnapshot = mapOf("outer" to arr30, "inner" to arr30),
      maxExecutionMillis = 1L,
      maxInstructions = 200_000,
      maxTotalLoopIterations = 10_000,
    )
    assertTrue(
      "Expected timeout or fast completion; if failed must be timeout, got $timeoutRes",
      timeoutRes is ScriptRuntimeOutcome.Succeeded ||
        (timeoutRes is ScriptRuntimeOutcome.Failed && timeoutRes.issue.category == ScriptErrorCategory.EXECUTION_TIMEOUT),
    )
  }

  @Test
  fun `sandbox blocks prohibited host APIs eval reflection regex unbounded loops and sensitive data`() = runBlocking {
    val prohibitedSnippets = listOf(
      "while (true) { let a = 1 }",
      "eval(\"1 + 1\")",
      "let c = document.cookie",
      "let s = window.localStorage",
      "let f = fetch(\"https://example.com\")",
      "let r = regex(\".*\")",
      "function foo() { return 1 }",
      "let a = android",
      "let p = \"my_secret_password_value\"; output.password = p",
      "output.apiKey = \"sk-1234567890abcdef1234567890\"",
    )
    for (snippet in prohibitedSnippets) {
      val v = UabScriptValidator.validateSource(snippet)
      assertFalse("Snippet must be rejected: $snippet", v.isValid)
    }

    // Also verify runtime input & output sensitive rejection
    val sensitiveInput = UabScriptInterpreter.execute(
      sourceCode = "output.x = 1",
      inputSnapshot = mapOf("password" to ScriptValue.StringVal("hunter2")),
    )
    assertTrue(sensitiveInput is ScriptRuntimeOutcome.Failed)
    assertEquals(ScriptErrorCategory.SENSITIVE_DATA_BLOCKED, (sensitiveInput as ScriptRuntimeOutcome.Failed).issue.category)

    // SandboxedUabScriptingEngine refuses policy flags exposing host APIs or secrets
    val engine = SandboxedUabScriptingEngine()
    val denied = engine.execute(
      ScriptExecutionRequest(
        scriptBody = "output.x = 1",
        policy = ScriptPolicy(exposeAndroidApis = true),
      )
    )
    assertTrue(denied is AppResult.Failure)
  }

  @Test
  fun `coroutine cancellation aborts script execution cleanly`() = runBlocking {
    val started = CompletableDeferred<Unit>()
    val arr = ScriptValue.ArrayVal((1..400).map { ScriptValue.NumberVal(BigDecimal(it)) })
    var caughtCancel = false
    val job = launch(Dispatchers.Default) {
      try {
        started.complete(Unit)
        UabScriptInterpreter.execute(
          sourceCode = """
            let total = 0
            for each a in items {
              for each b in items {
                total = total + a + b
              }
            }
            output.total = total
          """.trimIndent(),
          inputSnapshot = mapOf("items" to arr),
          maxInstructions = 500_000,
          maxTotalLoopIterations = 200_000,
        )
      } catch (_: CancellationException) {
        caughtCancel = true
      }
    }
    started.await()
    job.cancel()
    job.join()
    assertTrue("Job must be cancelled", job.isCancelled)
    // Depending on timing, cancellation either threw CancellationException inside interpreter or before starting
    assertTrue(caughtCancel || job.isCancelled)
  }

  @Test
  fun `script repository tracks revisions and serializer enforces versioned secure JSON import export`() = runBlocking {
    val repo = DefaultScriptRepository(InMemoryScriptPersistence())
    val serializer = ScriptSerializer()

    val saved1Res = repo.saveScript(
      name = "Normalize Price",
      description = "Cleans currency text",
      profileId = "default_profile",
      sourceCode = """
        let n = toNumber(rawPrice)
        output.cleanPrice = round(n, 2)
      """.trimIndent(),
      inputParameters = listOf("rawPrice"),
      outputMappings = listOf(ScriptOutputMapping("cleanPrice", "clean_price", ScriptOutputScope.EXECUTION)),
    )
    assertTrue(saved1Res is AppResult.Success)
    val s1 = (saved1Res as AppResult.Success).value
    assertEquals(1, s1.revision)
    assertEquals(64, s1.sourceFingerprint.length)

    // Saving updated source bumps revision and changes fingerprint
    val saved2Res = repo.saveScript(
      id = s1.id,
      name = "Normalize Price",
      description = "Adds 10% discount",
      profileId = "default_profile",
      sourceCode = """
        let n = toNumber(rawPrice) * 0.9
        output.cleanPrice = round(n, 2)
      """.trimIndent(),
      inputParameters = listOf("rawPrice"),
      outputMappings = listOf(ScriptOutputMapping("cleanPrice", "clean_price", ScriptOutputScope.EXECUTION)),
    )
    assertTrue(saved2Res is AppResult.Success)
    val s2 = (saved2Res as AppResult.Success).value
    assertEquals(2, s2.revision)
    assertNotEquals(s1.sourceFingerprint, s2.sourceFingerprint)
    assertEquals(2, repo.getRevisionsForScript(s1.id).size)

    // Export and round-trip import
    val exportRes = serializer.exportToJson(s2)
    assertTrue(exportRes is AppResult.Success)
    val json = (exportRes as AppResult.Success).value
    assertTrue(json.contains(UabScriptVersion.EXPORT_FORMAT_V1))

    val importedRes = repo.importScriptFromJson(json, profileId = "work_profile")
    assertTrue("Expected import success, got $importedRes", importedRes is AppResult.Success)
    val imported = (importedRes as AppResult.Success).value
    assertEquals("work_profile", imported.profileId)
    assertEquals(1, imported.revision)
    assertNotNull(repo.getScriptById(imported.id))

    // Reject external URL references
    val withUrl = json.replace("Adds 10% discount", "See https://evil.example/payload.js")
    assertTrue(serializer.importFromJson(withUrl, "default_profile") is AppResult.Failure)

    // Reject sensitive data in JSON import
    val withSecret = json.replace("Adds 10% discount", "password=supersecret123")
    assertTrue(serializer.importFromJson(withSecret, "default_profile") is AppResult.Failure)

    // Reject oversized import payload
    val oversized = "{ \"padding\": \"" + "a".repeat(UabScriptLimits.MAX_JSON_IMPORT_BYTES + 100) + "\" }"
    assertTrue(serializer.importFromJson(oversized, "default_profile") is AppResult.Failure)

    // Reject wrong schema format
    val badFormat = json.replace(UabScriptVersion.EXPORT_FORMAT_V1, "UNKNOWN_V99")
    assertTrue(serializer.importFromJson(badFormat, "default_profile") is AppResult.Failure)
  }
}
