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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WorkflowSerializerAndRepositoryTest {

  private lateinit var persistence: InMemoryWorkflowPersistence
  private lateinit var workflowRepo: WorkflowRepository
  private lateinit var diagnostics: WorkflowDiagnostics
  private val existingRecordings = mutableSetOf("rec_linked_1")
  private val existingExtractions = mutableSetOf("ext_linked_1")

  @Before
  fun setUp() {
    persistence = InMemoryWorkflowPersistence()
    diagnostics = WorkflowDiagnostics()
    val lookup = object : WorkflowReferenceLookup {
      override suspend fun recordingExists(recordingId: String): Boolean = recordingId in existingRecordings
      override suspend fun actionExists(recordingId: String, actionId: String): Boolean = recordingId in existingRecordings
      override suspend fun extractionExists(extractionDefinitionId: String): Boolean =
        extractionDefinitionId in existingExtractions
    }
    workflowRepo = WorkflowRepository(
      persistence = persistence,
      diagnostics = diagnostics,
      referenceLookup = lookup,
    )
  }

  @Test
  fun `serializer exports and imports workflow JSON roundtrip and rejects malformed or sensitive payloads`() {
    val starter = WorkflowGraphValidator.createStarterWorkflow(
      id = "wf_export_1",
      name = "Order Status Check",
      description = "Checks order status and extracts tracking number",
      profileId = "default_profile",
    )
    val startId = starter.startNodeId!!
    val endId = starter.endNodeIds.single()
    val varNode = WorkflowNode(
      id = "node_var_1",
      nodeType = WorkflowNodeType.VARIABLE,
      displayName = "Set Order Ref",
      position = WorkflowNodePosition(140f, 190f),
      config = WorkflowNodeConfig.VariableConfig(
        operation = WorkflowVariableOperationType.SET,
        variableName = "order_ref",
        dataType = VariableDataType.STRING,
        valueExpression = "ORD-2026",
      ),
    )
    val enriched = starter.copy(
      graph = WorkflowGraph(
        nodes = listOf(
          starter.graph.nodes.first { it.id == startId },
          varNode,
          starter.graph.nodes.first { it.id == endId },
        ),
        connections = listOf(
          WorkflowConnection("c1", startId, WorkflowPorts.PORT_OUT, "node_var_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c2", "node_var_1", WorkflowPorts.PORT_OUT, endId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
        ),
      )
    )

    val exportResult = WorkflowSerializer.exportWorkflowJson(enriched)
    assertTrue(exportResult is AppResult.Success)
    val json = (exportResult as AppResult.Success).value
    assertTrue(json.contains("UAB_WORKFLOW_V1"))

    val importResult = WorkflowSerializer.importWorkflowJson(json, overrideProfileId = "profile_b")
    assertTrue("Expected import success: $importResult", importResult is AppResult.Success)
    val imported = (importResult as AppResult.Success).value
    assertEquals("Order Status Check", imported.name)
    assertEquals("profile_b", imported.profileId)
    assertEquals(3, imported.graph.nodes.size)
    assertEquals(2, imported.graph.connections.size)

    // Reject unknown JSON fields (ignoreUnknownKeys = false)
    val unknownFieldJson = json.replace("\"exportFormat\":\"UAB_WORKFLOW_V1\",", "\"exportFormat\":\"UAB_WORKFLOW_V1\",\"unexpectedHack\":true,")
    val resUnknown = WorkflowSerializer.importWorkflowJson(unknownFieldJson)
    assertTrue(resUnknown is AppResult.Failure)

    // Reject unsupported exportFormat
    val badFormatJson = json.replace("UAB_WORKFLOW_V1", "UAB_WORKFLOW_V99")
    assertTrue(WorkflowSerializer.importWorkflowJson(badFormatJson) is AppResult.Failure)

    // Reject oversized payload (> 512 KB)
    val oversizedJson = "a".repeat(WorkflowLimits.MAX_JSON_IMPORT_BYTES + 100)
    assertTrue(WorkflowSerializer.importWorkflowJson(oversizedJson) is AppResult.Failure)

    // Reject payload containing sensitive credentials / document.cookie
    val secretJson = json.replace("ORD-2026", "document.cookie")
    assertTrue(WorkflowSerializer.importWorkflowJson(secretJson) is AppResult.Failure)
  }

  @Test
  fun `repository supports create update revision history rename duplicate import collision avoidance and non-destructive delete`() = runBlocking {
    // 1. Create starter workflow
    val createRes = workflowRepo.createWorkflow(
      name = "Price Watcher",
      description = "Monitors product price",
      profileId = "default_profile",
    )
    assertTrue(createRes is AppResult.Success)
    val created = (createRes as AppResult.Success).value
    assertEquals(1, created.revision)
    assertEquals(2, created.graph.nodes.size)

    // 2. Add an ACTION node and EXTRACTION node and save -> revision increments to 2
    val startId = created.startNodeId!!
    val endId = created.endNodeIds.single()
    val actNode = WorkflowNode(
      id = "act_node_1",
      nodeType = WorkflowNodeType.ACTION,
      displayName = "Click Check",
      position = WorkflowNodePosition(120f, 170f),
      config = WorkflowNodeConfig.ActionConfig(
        actionType = RecordedActionType.CLICK,
        description = "Click Check",
        payload = RecordedActionPayload(pageUrl = "https://shop.example.com"),
        target = RecordedTargetMetadata(
          tagName = "button",
          elementCategory = "BUTTON",
          primarySelector = SerializedSelector("CSS", "#check-price"),
        ),
        sourceRecordingId = "rec_linked_1",
      ),
      linkedRecordingId = "rec_linked_1",
    )
    val extNode = WorkflowNode(
      id = "ext_node_1",
      nodeType = WorkflowNodeType.EXTRACTION,
      displayName = "Extract Price",
      position = WorkflowNodePosition(120f, 250f),
      config = WorkflowNodeConfig.ExtractionConfig(
        extractionDefinitionId = "ext_linked_1",
        outputVariableName = "price",
      ),
      linkedExtractionDefinitionId = "ext_linked_1",
    )
    val updatedDef = created.copy(
      graph = WorkflowGraph(
        nodes = listOf(
          created.graph.nodes.first { it.id == startId },
          actNode,
          extNode,
          created.graph.nodes.first { it.id == endId },
        ),
        connections = listOf(
          WorkflowConnection("c1", startId, WorkflowPorts.PORT_OUT, "act_node_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c2", "act_node_1", WorkflowPorts.PORT_OUT, "ext_node_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c3", "ext_node_1", WorkflowPorts.PORT_OUT, endId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
        ),
      )
    )
    val saveRes = workflowRepo.saveWorkflowDraft(updatedDef, snapshotSummary = "Added action and extraction")
    assertTrue(saveRes is AppResult.Success)
    val saved = (saveRes as AppResult.Success).value
    assertEquals(2, saved.revision)
    assertTrue(saved.lastCompiledFingerprint != null)

    val revisions = workflowRepo.getRevisions(saved.id)
    assertEquals(2, revisions.size)
    assertEquals(2, revisions.first().revisionNumber)

    // 3. Rename workflow
    val renameRes = workflowRepo.renameWorkflow(saved.id, "Price Watcher Pro", "Updated description")
    assertTrue(renameRes is AppResult.Success)
    assertEquals("Price Watcher Pro", (renameRes as AppResult.Success).value.name)

    // 4. Duplicate workflow -> generates distinct workflow ID, node IDs, and connection IDs while preserving linked recording/extraction IDs
    val dupRes = workflowRepo.duplicateWorkflow(saved.id, "Price Watcher Copy")
    assertTrue(dupRes is AppResult.Success)
    val duplicated = (dupRes as AppResult.Success).value
    assertNotEquals(saved.id, duplicated.id)
    assertEquals(1, duplicated.revision)
    assertTrue(duplicated.graph.nodes.map { it.id }.intersect(saved.graph.nodes.map { it.id }.toSet()).isEmpty())
    assertTrue(duplicated.graph.connections.map { it.id }.intersect(saved.graph.connections.map { it.id }.toSet()).isEmpty())
    val dupAction = duplicated.graph.nodes.first { it.nodeType == WorkflowNodeType.ACTION }
    val dupExt = duplicated.graph.nodes.first { it.nodeType == WorkflowNodeType.EXTRACTION }
    assertEquals("rec_linked_1", dupAction.linkedRecordingId)
    assertEquals("ext_linked_1", dupExt.linkedExtractionDefinitionId)

    // 5. Export and re-import while original still exists -> assigns a fresh workflow ID instead of overwriting
    val exportedJson = (workflowRepo.exportJson(saved.id) as AppResult.Success).value
    val importedRes = workflowRepo.importWorkflowJson(exportedJson, targetProfileId = "default_profile")
    assertTrue(importedRes is AppResult.Success)
    val imported = (importedRes as AppResult.Success).value
    assertNotEquals(saved.id, imported.id)

    // 6. Delete workflow cascades nodes/connections/revisions and preserves referenced recordings/extractions
    workflowRepo.deleteWorkflow(saved.id)
    assertNull(workflowRepo.getWorkflow(saved.id))
    assertTrue(workflowRepo.getRevisions(saved.id).isEmpty())
    assertTrue("rec_linked_1" in existingRecordings)
    assertTrue("ext_linked_1" in existingExtractions)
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
      return WorkflowGraphAggregate(
        definition = def,
        nodes = nodes[workflowId].orEmpty(),
        connections = conns[workflowId].orEmpty(),
      )
    }
    override suspend fun getRevisions(workflowId: String, limit: Int): List<WorkflowGraphRevisionEntity> =
      revs[workflowId].orEmpty().sortedByDescending { it.revisionNumber }.take(limit)

    override suspend fun saveWorkflowGraph(
      definition: WorkflowGraphDefinitionEntity,
      nodes: List<WorkflowGraphNodeEntity>,
      connections: List<WorkflowGraphConnectionEntity>,
      revisionEntry: WorkflowGraphRevisionEntity?,
    ) {
      defs.value = defs.value.filterNot { it.id == definition.id } + definition
      this.nodes[definition.id] = nodes
      this.conns[definition.id] = connections
      if (revisionEntry != null) {
        revs.getOrPut(definition.id) { mutableListOf() }.add(revisionEntry)
      }
    }

    override suspend fun updateCompilationState(
      workflowId: String,
      revision: Int,
      compiledFingerprint: String,
      updatedAtMillis: Long,
    ) {
      defs.value = defs.value.map {
        if (it.id == workflowId) {
          it.copy(
            lastCompiledFingerprint = compiledFingerprint,
            lastCompiledRevision = revision,
            updatedAtMillis = updatedAtMillis,
          )
        } else {
          it
        }
      }
    }

    override suspend fun deleteWorkflow(workflowId: String) {
      defs.value = defs.value.filterNot { it.id == workflowId }
      nodes.remove(workflowId)
      conns.remove(workflowId)
      revs.remove(workflowId)
    }

    override suspend fun deleteWorkflowsForProfile(profileId: String) {
      val ids = defs.value.filter { it.profileId == profileId }.map { it.id }
      ids.forEach { deleteWorkflow(it) }
    }
  }
}
