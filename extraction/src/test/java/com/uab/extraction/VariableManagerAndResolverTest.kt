package com.uab.extraction

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VariableManagerAndResolverTest {

  @Test
  fun `supports CRUD exists list and strict scope isolation across executions and profiles`() = runBlocking {
    val persistence = InMemoryExtractionPersistence()
    val manager = VariableManager(persistence)

    // Create USER_DEFINED variable for profile p1
    val created = manager.createVariable(
      name = "coupon_code",
      valueJson = "\"VIP20\"",
      dataType = VariableDataType.STRING,
      scope = VariableScope.USER_DEFINED,
      profileId = "p1",
      description = "Promo code",
    )
    assertTrue(created is VariableResult.Success)
    val userVar = (created as VariableResult.Success).value
    assertTrue(manager.variableExists("coupon_code", profileId = "p1"))
    assertFalse(manager.variableExists("coupon_code", profileId = "p2"))

    // Set execution variable only visible inside exec_1 + profile p1
    val execRes = manager.setExecutionVariable(
      executionId = "exec_1",
      profileId = "p1",
      name = "product",
      valueJson = """{"name":"Phone","price":699,"tags":["5g","oled"]}""",
      scope = VariableScope.EXTRACTION_RESULT,
    )
    assertTrue(execRes is VariableResult.Success)

    assertEquals(2, manager.listVariables(executionId = "exec_1", profileId = "p1").size)
    assertTrue(manager.listVariables(executionId = "exec_2", profileId = "p1").none { it.name == "product" })
    assertTrue(manager.listVariables(executionId = "exec_1", profileId = "p2").isEmpty())

    // Update USER_DEFINED variable
    val updated = manager.updateVariable(
      variableId = userVar.id,
      name = "coupon_code",
      valueJson = "\"VIP25\"",
      dataType = VariableDataType.STRING,
      scope = VariableScope.USER_DEFINED,
      profileId = "p1",
    )
    assertTrue(updated is VariableResult.Success)
    val readBack = manager.readVariable("coupon_code", profileId = "p1") as VariableResult.Success
    assertEquals("\"VIP25\"", readBack.value.valueJson)

    // Clearing execution variables preserves USER_DEFINED variables
    manager.clearExecutionVariables("exec_1")
    assertFalse(manager.variableExists("product", executionId = "exec_1", profileId = "p1"))
    assertTrue(manager.variableExists("coupon_code", profileId = "p1"))

    manager.deleteVariable(userVar.id)
    assertFalse(manager.variableExists("coupon_code", profileId = "p1"))
  }

  @Test
  fun `rejects sensitive names and nested secret values at write time`() = runBlocking {
    val manager = VariableManager(InMemoryExtractionPersistence())

    val sensitiveName = manager.createVariable(
      name = "api_token",
      valueJson = "\"abc\"",
      scope = VariableScope.USER_DEFINED,
    )
    assertEquals(VariableErrorCode.SENSITIVE_VALUE_REJECTED, (sensitiveName as VariableResult.Failure).code)

    val nestedSecretValue = manager.createVariable(
      name = "checkout_data",
      valueJson = """{"label":"Order","secret_payload":"Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig"}""",
      scope = VariableScope.USER_DEFINED,
    )
    assertEquals(VariableErrorCode.SENSITIVE_VALUE_REJECTED, (nestedSecretValue as VariableResult.Failure).code)
  }

  @Test
  fun `resolves nested JSON paths and scalar templates without silent empty string fallback`() {
    val vars = mapOf(
      "product" to UabVariable(
        id = "v1",
        name = "product",
        dataType = VariableDataType.OBJECT,
        valueJson = """{"name":"Camera","price":499.5,"variants":[{"sku":"CAM-BLK","inStock":true}]}""",
        scope = VariableScope.EXTRACTION_RESULT,
      ),
      "matrix" to UabVariable(
        id = "v2",
        name = "matrix",
        dataType = VariableDataType.ARRAY,
        valueJson = """[["A1","B1"],["A2","B2"]]""",
        scope = VariableScope.EXTRACTION_RESULT,
      ),
    )

    val ok = VariableResolver.interpolateScalarTemplate(
      "Order {{product.name}} ({{product.variants[0].sku}}) cell={{matrix[1][0]}} total={{product.price}}",
      vars,
    )
    assertTrue(ok is VariableResult.Success)
    assertEquals("Order Camera (CAM-BLK) cell=A2 total=499.5", (ok as VariableResult.Success).value)

    // Missing variable must return VARIABLE_NOT_FOUND
    val missing = VariableResolver.interpolateScalarTemplate("Hi {{unknown_var}}", vars)
    assertEquals(VariableErrorCode.VARIABLE_NOT_FOUND, (missing as VariableResult.Failure).code)

    // Interpolating an OBJECT directly into scalar string must return VARIABLE_TYPE_MISMATCH
    val objectAsScalar = VariableResolver.interpolateScalarTemplate("{{product}}", vars)
    assertEquals(VariableErrorCode.VARIABLE_TYPE_MISMATCH, (objectAsScalar as VariableResult.Failure).code)

    // Out-of-bounds index
    val oob = VariableResolver.interpolateScalarTemplate("{{matrix[9][0]}}", vars)
    assertEquals(VariableErrorCode.INDEX_OUT_OF_BOUNDS, (oob as VariableResult.Failure).code)

    // Invalid path syntax
    val badSyntax = VariableResolver.parsePath("product..name")
    assertEquals(VariableErrorCode.INVALID_PATH, (badSyntax as VariableResult.Failure).code)
  }
}
