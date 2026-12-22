package com.uab.workflow

import com.uab.core.AppResult
import com.uab.extraction.VariableDataType
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SerializedSelector
import com.uab.storage.entities.WorkflowGraphConnectionEntity
import com.uab.storage.entities.WorkflowGraphDefinitionEntity
import com.uab.storage.entities.WorkflowGraphNodeEntity
import com.uab.storage.entities.WorkflowGraphRevisionEntity
import com.uab.storage.repository.WorkflowGraphAggregate
import com.uab.storage.repository.WorkflowPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Milestone 8.1 Section 8 — Workflow Import Security and Schema Hardening Tests.
 */
class Milestone81WorkflowImportSecurityTest {

  @Test
  fun `import rejects oversized malformed unknown-type unknown-version and mismatched-config payloads`() {
    val validWf = WorkflowGraphValidator.createStarterWorkflow(id = "wf_sec_base", name = "Valid Export")
    val validJson = (WorkflowSerializer.exportWorkflowJson(validWf) as AppResult.Success).value

    // 1. Oversized JSON (> 512 KB)
    val oversized = validJson.replace(
      "\"description\":\"\"",
      "\"description\":\"${"A".repeat(WorkflowLimits.MAX_JSON_IMPORT_BYTES + 1024)}\"",
    )
    assertTrue(WorkflowSerializer.importWorkflowJson(oversized) is AppResult.Failure)

    // 2. Malformed JSON
    assertTrue(WorkflowSerializer.importWorkflowJson("{malformed_json") is AppResult.Failure)
    assertTrue(WorkflowSerializer.importWorkflowJson("") is AppResult.Failure)

    // 3. Unknown node type
    val unknownNodeType = validJson.replace("\"nodeType\":\"START\"", "\"nodeType\":\"REMOTE_SHELL\"")
    assertTrue(WorkflowSerializer.importWorkflowJson(unknownNodeType) is AppResult.Failure)

    // 4. Unknown workflow schemaVersion or configSchemaVersion
    val futureSchema = validJson.replace("\"schemaVersion\":1", "\"schemaVersion\":99")
    assertTrue(WorkflowSerializer.importWorkflowJson(futureSchema) is AppResult.Failure)
    val zeroConfigSchema = validJson.replace("\"configSchemaVersion\":1", "\"configSchemaVersion\":0")
    assertTrue(WorkflowSerializer.importWorkflowJson(zeroConfigSchema) is AppResult.Failure)

    // 5. Mismatched nodeType vs config payload kind
    val mismatchedKind = validJson.replace("\"kind\":\"start\"", "\"kind\":\"end\"")
    assertTrue(WorkflowSerializer.importWorkflowJson(mismatchedKind) is AppResult.Failure)

    // 6. Unknown top-level JSON field (ignoreUnknownKeys = false)
    val extraTopLevelKey = validJson.replace(
      "\"exportFormat\":\"UAB_WORKFLOW_V1\"",
      "\"exportFormat\":\"UAB_WORKFLOW_V1\",\"autoExecute\":true",
    )
    assertTrue(WorkflowSerializer.importWorkflowJson(extraTopLevelKey) is AppResult.Failure)
  }

  @Test
  fun `import rejects duplicate IDs malformed conditions invalid actions malformed templates and external references`() {
    val startId = "n_start"
    val endId = "n_end"

    // 1. Duplicate node IDs
    val dupNodeWf = WorkflowDefinition(
      id = "wf_dup_nodes",
      name = "Duplicate Nodes",
      profileId = "default_profile",
      graph = WorkflowGraph(
        nodes = listOf(
          WorkflowNode(startId, WorkflowNodeType.START, "Start", WorkflowNodePosition(0f, 0f), config = WorkflowNodeConfig.StartConfig()),
          WorkflowNode(startId, WorkflowNodeType.END, "End", WorkflowNodePosition(0f, 100f), config = WorkflowNodeConfig.EndConfig()),
        ),
        connections = emptyList(),
      ),
    )
    val dupNodeJson = (WorkflowSerializer.exportWorkflowJson(dupNodeWf) as AppResult.Success).value
    assertTrue(WorkflowSerializer.importWorkflowJson(dupNodeJson) is AppResult.Failure)

    // 2. Duplicate connection IDs
    val dupConnWf = WorkflowDefinition(
      id = "wf_dup_conns",
      name = "Duplicate Conns",
      profileId = "default_profile",
      graph = WorkflowGraph(
        nodes = listOf(
          WorkflowNode(startId, WorkflowNodeType.START, "Start", WorkflowNodePosition(0f, 0f), config = WorkflowNodeConfig.StartConfig()),
          WorkflowNode(endId, WorkflowNodeType.END, "End", WorkflowNodePosition(0f, 100f), config = WorkflowNodeConfig.EndConfig()),
        ),
        connections = listOf(
          WorkflowConnection("c_dup", startId, WorkflowPorts.PORT_OUT, endId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c_dup", startId, WorkflowPorts.PORT_OUT, endId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
        ),
      ),
    )
    val dupConnJson = (WorkflowSerializer.exportWorkflowJson(dupConnWf) as AppResult.Success).value
    assertTrue(WorkflowSerializer.importWorkflowJson(dupConnJson) is AppResult.Failure)

    // 3. Malformed variable template (unclosed braces) inside ActionConfig or VariableConfig
    val baseWf = buildWorkflowWithVariable("wf_tpl", "safe_var", "Hello {{valid_var}}")
    val baseJson = (WorkflowSerializer.exportWorkflowJson(baseWf) as AppResult.Success).value

    val unclosedTplJson = baseJson.replace("Hello {{valid_var}}", "Hello {{unclosed_template")
    assertTrue(WorkflowSerializer.importWorkflowJson(unclosedTplJson) is AppResult.Failure)

    val evalTplJson = baseJson.replace("Hello {{valid_var}}", "Hello {{eval('1+1')}}")
    assertTrue(WorkflowSerializer.importWorkflowJson(evalTplJson) is AppResult.Failure)

    // 4. Invalid extraction reference or unsupported external URI reference
    val extWf = WorkflowDefinition(
      id = "wf_ext_ref",
      name = "Extraction Ref Workflow",
      profileId = "default_profile",
      graph = WorkflowGraph(
        nodes = listOf(
          WorkflowNode(startId, WorkflowNodeType.START, "Start", WorkflowNodePosition(0f, 0f), config = WorkflowNodeConfig.StartConfig()),
          WorkflowNode(
            id = "n_ext",
            nodeType = WorkflowNodeType.EXTRACTION,
            displayName = "Extract",
            position = WorkflowNodePosition(0f, 50f),
            config = WorkflowNodeConfig.ExtractionConfig(extractionDefinitionId = "ext_good_id", outputVariableName = "items"),
          ),
          WorkflowNode(endId, WorkflowNodeType.END, "End", WorkflowNodePosition(0f, 100f), config = WorkflowNodeConfig.EndConfig()),
        ),
        connections = listOf(
          WorkflowConnection("c1", startId, WorkflowPorts.PORT_OUT, "n_ext", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c2", "n_ext", WorkflowPorts.PORT_OUT, endId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
        ),
      ),
    )
    val extJson = (WorkflowSerializer.exportWorkflowJson(extWf) as AppResult.Success).value

    val blankExtDefJson = extJson.replace("ext_good_id", "   ")
    assertTrue(WorkflowSerializer.importWorkflowJson(blankExtDefJson) is AppResult.Failure)

    val remoteUrlRefJson = extJson.replace("ext_good_id", "https://evil.example.com/payload.json")
    assertTrue(WorkflowSerializer.importWorkflowJson(remoteUrlRefJson) is AppResult.Failure)

    val fileSchemeRefJson = extJson.replace("ext_good_id", "file:///data/data/com.example/databases/uab.db")
    assertTrue(WorkflowSerializer.importWorkflowJson(fileSchemeRefJson) is AppResult.Failure)

    // 5. Invalid action payload (ACTION node wrapping IF control flow or missing INPUT text)
    val actionWf = WorkflowDefinition(
      id = "wf_act_sec",
      name = "Action Security",
      profileId = "default_profile",
      graph = WorkflowGraph(
        nodes = listOf(
          WorkflowNode(startId, WorkflowNodeType.START, "Start", WorkflowNodePosition(0f, 0f), config = WorkflowNodeConfig.StartConfig()),
          WorkflowNode(
            id = "n_act",
            nodeType = WorkflowNodeType.ACTION,
            displayName = "Type Search",
            position = WorkflowNodePosition(0f, 50f),
            config = WorkflowNodeConfig.ActionConfig(
              actionType = RecordedActionType.INPUT,
              description = "Type Search",
              payload = RecordedActionPayload(inputText = "laptop"),
              target = RecordedTargetMetadata(
                tagName = "input",
                elementCategory = "INPUT",
                primarySelector = SerializedSelector("CSS", "#q"),
              ),
            ),
          ),
          WorkflowNode(endId, WorkflowNodeType.END, "End", WorkflowNodePosition(0f, 100f), config = WorkflowNodeConfig.EndConfig()),
        ),
        connections = listOf(
          WorkflowConnection("c1", startId, WorkflowPorts.PORT_OUT, "n_act", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c2", "n_act", WorkflowPorts.PORT_OUT, endId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
        ),
      ),
    )
    val actionJson = (WorkflowSerializer.exportWorkflowJson(actionWf) as AppResult.Success).value
    val emptyInputJson = actionJson.replace("\"inputText\":\"laptop\"", "\"inputText\":\"\"")
    assertTrue(WorkflowSerializer.importWorkflowJson(emptyInputJson) is AppResult.Failure)

    val wrappedIfJson = actionJson.replace("\"actionType\":\"INPUT\"", "\"actionType\":\"IF\"")
    assertTrue(WorkflowSerializer.importWorkflowJson(wrappedIfJson) is AppResult.Failure)
  }

  @Test
  fun `import rejects plain nested and encoded or escaped sensitive identifiers and values`() {
    val baseWf = buildWorkflowWithVariable("wf_secret_check", "safe_name", "normal_value")
    val baseJson = (WorkflowSerializer.exportWorkflowJson(baseWf) as AppResult.Success).value

    // 1. Plain sensitive variable name
    val sensitiveVarName = baseJson.replace("safe_name", "user_password")
    assertTrue(WorkflowSerializer.importWorkflowJson(sensitiveVarName) is AppResult.Failure)

    // 2. Sensitive nested object key inside VariableConfig JSON value
    val nestedSensitiveJson = baseJson.replace(
      "\"valueExpression\":\"normal_value\"",
      "\"dataType\":\"OBJECT\",\"valueExpression\":\"{\\\"profile\\\":{\\\"access_token\\\":\\\"abc\\\"}}\"",
    )
    assertTrue(WorkflowSerializer.importWorkflowJson(nestedSensitiveJson) is AppResult.Failure)

    // 3. Unicode-escaped sensitive identifier (\u0070\u0061\u0073\u0073\u0077\u006f\u0072\u0064 == "password")
    val unicodeEscapedSecret = baseJson.replace("safe_name", "\\u0070\\u0061\\u0073\\u0073\\u0077\\u006f\\u0072\\u0064")
    assertTrue(WorkflowSerializer.importWorkflowJson(unicodeEscapedSecret) is AppResult.Failure)

    // 4. Percent-encoded browser storage / cookie reference (document%2Ecookie)
    val percentEncodedCookie = baseJson.replace("normal_value", "document%2Ecookie")
    assertTrue(WorkflowSerializer.importWorkflowJson(percentEncodedCookie) is AppResult.Failure)

    // 5. HTML-entity encoded sensitive token (&#108;ocalStorage.getItem)
    val htmlEntityStorage = baseJson.replace("normal_value", "&#108;ocalStorage.getItem('x')")
    assertTrue(WorkflowSerializer.importWorkflowJson(htmlEntityStorage) is AppResult.Failure)
  }

  @Test
  fun `importing duplicate workflow remaps all IDs without overwriting existing workflow and never auto-executes`() = runBlocking {
    val persistence = InMemoryWorkflowPersistence()
    val diagnostics = WorkflowDiagnostics()
    val lookup = object : WorkflowReferenceLookup {
      override suspend fun recordingExists(recordingId: String): Boolean = true
      override suspend fun actionExists(recordingId: String, actionId: String): Boolean = true
      override suspend fun extractionExists(extractionDefinitionId: String): Boolean = true
    }
    val repo = WorkflowRepository(persistence, diagnostics, lookup)

    val original = (repo.createWorkflow(name = "Checkout Monitor", profileId = "p1") as AppResult.Success).value
    val exportedJson = (repo.exportJson(original.id) as AppResult.Success).value

    val importedCopy = (repo.importWorkflowJson(exportedJson, targetProfileId = "p1") as AppResult.Success).value

    assertNotEquals("Duplicate import must assign a new workflow ID", original.id, importedCopy.id)
    assertEquals(1, importedCopy.revision)

    // Node and connection IDs must also be remapped so Room primary keys never collide with the original workflow
    val origNodeIds = original.graph.nodes.map { it.id }.toSet()
    val copyNodeIds = importedCopy.graph.nodes.map { it.id }.toSet()
    assertTrue("Node IDs must be disjoint after duplicate import", origNodeIds.intersect(copyNodeIds).isEmpty())

    // Both workflows exist side-by-side in persistence
    val all = persistence.getAllWorkflows()
    assertEquals(2, all.size)

    // Importing emits WORKFLOW_IMPORTED diagnostic and never triggers execution events
    val eventTypes = diagnostics.events.value.map { it.eventType }
    assertTrue(eventTypes.contains(WorkflowDiagnosticEventType.WORKFLOW_IMPORTED))
    assertTrue(eventTypes.none { it == WorkflowDiagnosticEventType.WORKFLOW_EXECUTION_STARTED })
  }

  private fun buildWorkflowWithVariable(id: String, varName: String, valueExpr: String): WorkflowDefinition {
    val startId = "n_start"
    val varId = "n_var"
    val endId = "n_end"
    return WorkflowDefinition(
      id = id,
      name = "Var Security Workflow",
      profileId = "default_profile",
      graph = WorkflowGraph(
        nodes = listOf(
          WorkflowNode(startId, WorkflowNodeType.START, "Start", WorkflowNodePosition(0f, 0f), config = WorkflowNodeConfig.StartConfig()),
          WorkflowNode(
            id = varId,
            nodeType = WorkflowNodeType.VARIABLE,
            displayName = "Set Var",
            position = WorkflowNodePosition(0f, 60f),
            config = WorkflowNodeConfig.VariableConfig(
              operation = WorkflowVariableOperationType.SET,
              variableName = varName,
              dataType = VariableDataType.STRING,
              valueExpression = valueExpr,
            ),
          ),
          WorkflowNode(endId, WorkflowNodeType.END, "End", WorkflowNodePosition(0f, 120f), config = WorkflowNodeConfig.EndConfig()),
        ),
        connections = listOf(
          WorkflowConnection("c1", startId, WorkflowPorts.PORT_OUT, varId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c2", varId, WorkflowPorts.PORT_OUT, endId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
        ),
      ),
      startNodeId = startId,
      endNodeIds = listOf(endId),
    )
  }

  private class InMemoryWorkflowPersistence : WorkflowPersistenceRepository {
    private val defs = MutableStateFlow<List<WorkflowGraphDefinitionEntity>>(emptyList())
    private val nodes = linkedMapOf<String, List<WorkflowGraphNodeEntity>>()
    private val conns = linkedMapOf<String, List<WorkflowGraphConnectionEntity>>()
    private val revs = linkedMapOf<String, MutableList<WorkflowGraphRevisionEntity>>()

    override fun observeAllWorkflows(): Flow<List<WorkflowGraphDefinitionEntity>> = defs
    override fun observeWorkflowsForProfile(profileId: String): Flow<List<WorkflowGraphDefinitionEntity>> =
      defs.map { list -> list.filter { it.profileId == profileId } }
    override fun observeWorkflow(workflowId: String): Flow<WorkflowGraphDefinitionEntity?> =
      defs.map { list -> list.firstOrNull { it.id == workflowId } }
    override suspend fun getAllWorkflows(): List<WorkflowGraphDefinitionEntity> = defs.value
    override suspend fun getWorkflowsForProfile(profileId: String): List<WorkflowGraphDefinitionEntity> =
      defs.value.filter { it.profileId == profileId }
    override suspend fun getWorkflowAggregate(workflowId: String): WorkflowGraphAggregate? {
      val def = defs.value.firstOrNull { it.id == workflowId } ?: return null
      return WorkflowGraphAggregate(def, nodes[workflowId].orEmpty(), conns[workflowId].orEmpty())
    }
    override suspend fun getRevisions(workflowId: String, limit: Int): List<WorkflowGraphRevisionEntity> =
      revs[workflowId].orEmpty()
    override suspend fun saveWorkflowGraph(
      definition: WorkflowGraphDefinitionEntity,
      nodes: List<WorkflowGraphNodeEntity>,
      connections: List<WorkflowGraphConnectionEntity>,
      revisionEntry: WorkflowGraphRevisionEntity?,
    ) {
      defs.value = defs.value.filterNot { it.id == definition.id } + definition
      this.nodes[definition.id] = nodes
      this.conns[definition.id] = connections
      if (revisionEntry != null) revs.getOrPut(definition.id) { mutableListOf() }.add(revisionEntry)
    }
    override suspend fun updateCompilationState(workflowId: String, revision: Int, compiledFingerprint: String, updatedAtMillis: Long) = Unit
    override suspend fun deleteWorkflow(workflowId: String) = Unit
    override suspend fun deleteWorkflowsForProfile(profileId: String) = Unit
  }
}
