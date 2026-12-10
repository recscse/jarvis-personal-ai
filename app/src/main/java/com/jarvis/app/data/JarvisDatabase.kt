package com.jarvis.app.data

import android.content.Context
import androidx.room.Room
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.jarvis.core.domain.*
import com.jarvis.core.execution.ExecutionJournal
import com.jarvis.core.orchestration.PlanValidator
import com.jarvis.core.orchestration.TaskStateMachine
import com.jarvis.core.ports.TaskRepository
import java.time.Instant

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey val taskId: String,
    val question: String,
    val status: String,
    val onlineResearchEnabled: Boolean,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long
)

@Entity(tableName = "plans")
data class PlanEntity(
    @PrimaryKey val planId: String,
    val taskId: String,
    val version: Int,
    val objective: String,
    val expectedFinalOutcome: String
)

@Entity(tableName = "plan_steps", primaryKeys = ["planId", "stepId"])
data class PlanStepEntity(
    val planId: String,
    val stepId: String,
    val type: String,
    val expectedPostcondition: String,
    val status: String,
    val position: Int
)

@Entity(tableName = "plan_step_dependencies", primaryKeys = ["planId", "stepId", "dependsOnStepId"])
data class PlanStepDependencyEntity(
    val planId: String,
    val stepId: String,
    val dependsOnStepId: String
)

@Entity(tableName = "plan_stop_conditions", primaryKeys = ["planId", "condition"])
data class PlanStopConditionEntity(val planId: String, val condition: String)

@Entity(tableName = "task_events")
data class TaskEventEntity(
    @PrimaryKey(autoGenerate = true) val eventId: Long = 0,
    val taskId: String,
    val fromStatus: String?,
    val toStatus: String,
    val occurredAtEpochMillis: Long
)

@Entity(tableName = "action_executions")
data class ActionExecutionEntity(
    @PrimaryKey val executionKey: String,
    val taskId: String,
    val planId: String,
    val stepId: String,
    val capabilityId: String,
    val actionDigest: String,
    val externalExecutionId: String?,
    val status: String,
    val sideEffectState: String,
    val errorCode: String?,
    val startedAtEpochMillis: Long,
    val recordedAtEpochMillis: Long?
)

@Entity(tableName = "step_events")
data class StepEventEntity(
    @PrimaryKey(autoGenerate = true) val eventId: Long = 0,
    val planId: String,
    val stepId: String,
    val fromStatus: String,
    val toStatus: String,
    val occurredAtEpochMillis: Long
)

@Dao
abstract class JarvisDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertTask(task: TaskEntity)

    @Query("SELECT * FROM tasks WHERE taskId = :taskId LIMIT 1")
    abstract suspend fun findTask(taskId: String): TaskEntity?

    @Query("UPDATE tasks SET status = :next, updatedAtEpochMillis = :at WHERE taskId = :taskId AND status = :expected")
    abstract suspend fun compareAndSetTaskStatus(taskId: String, expected: String, next: String, at: Long): Int

    @Insert
    abstract suspend fun insertTaskEvent(event: TaskEventEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertPlan(plan: PlanEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertPlanSteps(steps: List<PlanStepEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertDependencies(dependencies: List<PlanStepDependencyEntity>)

    @Query("DELETE FROM plan_steps WHERE planId = :planId")
    abstract suspend fun deletePlanSteps(planId: String)

    @Query("DELETE FROM plan_step_dependencies WHERE planId = :planId")
    abstract suspend fun deleteDependencies(planId: String)

    @Query("DELETE FROM plan_stop_conditions WHERE planId = :planId")
    abstract suspend fun deleteStopConditions(planId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertStopConditions(conditions: List<PlanStopConditionEntity>)

    @Query("SELECT * FROM plan_stop_conditions WHERE planId = :planId")
    abstract suspend fun findStopConditions(planId: String): List<PlanStopConditionEntity>

    @Query("SELECT * FROM plans WHERE planId = :planId LIMIT 1")
    abstract suspend fun findPlan(planId: String): PlanEntity?

    @Query("SELECT * FROM plans WHERE taskId = :taskId ORDER BY version DESC LIMIT 1")
    abstract suspend fun findLatestPlan(taskId: String): PlanEntity?

    @Query("SELECT * FROM plan_steps WHERE planId = :planId ORDER BY position")
    abstract suspend fun findPlanSteps(planId: String): List<PlanStepEntity>

    @Query("SELECT * FROM plan_step_dependencies WHERE planId = :planId")
    abstract suspend fun findDependencies(planId: String): List<PlanStepDependencyEntity>

    @Query("UPDATE plan_steps SET status = :next WHERE planId = :planId AND stepId = :stepId AND status = :expected")
    abstract suspend fun compareAndSetStepStatus(planId: String, stepId: String, expected: String, next: String): Int

    @Insert
    abstract suspend fun insertStepEvent(event: StepEventEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertActionExecution(execution: ActionExecutionEntity)

    @Query("UPDATE action_executions SET externalExecutionId = :externalExecutionId, status = :status, sideEffectState = :sideEffectState, errorCode = :errorCode, recordedAtEpochMillis = :recordedAt WHERE executionKey = :executionKey")
    abstract suspend fun updateActionExecution(executionKey: String, externalExecutionId: String?, status: String, sideEffectState: String, errorCode: String?, recordedAt: Long): Int

    @Query("SELECT * FROM action_executions WHERE taskId = :taskId AND planId = :planId AND stepId = :stepId ORDER BY startedAtEpochMillis DESC LIMIT 1")
    abstract suspend fun latestExecution(taskId: String, planId: String, stepId: String): ActionExecutionEntity?

    @Transaction
    open suspend fun createTaskWithEvent(task: TaskEntity) {
        insertTask(task)
        insertTaskEvent(TaskEventEntity(
            taskId = task.taskId, fromStatus = null, toStatus = task.status,
            occurredAtEpochMillis = task.createdAtEpochMillis
        ))
    }

    @Transaction
    open suspend fun transitionTaskWithEvent(taskId: String, expected: String, next: String, at: Long) {
        val changed = compareAndSetTaskStatus(taskId, expected, next, at)
        check(changed == 1) { "Task status changed concurrently or task does not exist." }
        insertTaskEvent(TaskEventEntity(taskId = taskId, fromStatus = expected, toStatus = next, occurredAtEpochMillis = at))
    }

    @Transaction
    open suspend fun replacePlan(
        plan: PlanEntity,
        steps: List<PlanStepEntity>,
        dependencies: List<PlanStepDependencyEntity>,
        stopConditions: List<PlanStopConditionEntity>
    ) {
        upsertPlan(plan)
        deletePlanSteps(plan.planId)
        deleteDependencies(plan.planId)
        deleteStopConditions(plan.planId)
        if (steps.isNotEmpty()) insertPlanSteps(steps)
        if (dependencies.isNotEmpty()) insertDependencies(dependencies)
        if (stopConditions.isNotEmpty()) insertStopConditions(stopConditions)
    }

    @Transaction
    open suspend fun transitionStepWithEvent(planId: String, stepId: String, expected: String, next: String, at: Long) {
        val changed = compareAndSetStepStatus(planId, stepId, expected, next)
        check(changed == 1) { "Step status changed concurrently or step does not exist." }
        insertStepEvent(StepEventEntity(
            planId = planId, stepId = stepId, fromStatus = expected,
            toStatus = next, occurredAtEpochMillis = at
        ))
    }

    @Transaction
    open suspend fun beginExecutionAndTransitionStep(
        planId: String, stepId: String, at: Long, execution: ActionExecutionEntity
    ) {
        val changed = compareAndSetStepStatus(planId, stepId, StepStatus.READY.name, StepStatus.RUNNING.name)
        check(changed == 1) { "Step is not READY; dispatch must not start." }
        upsertActionExecution(execution)
        insertStepEvent(StepEventEntity(
            planId = planId, stepId = stepId, fromStatus = StepStatus.READY.name,
            toStatus = StepStatus.RUNNING.name, occurredAtEpochMillis = at
        ))
    }

    @Transaction
    open suspend fun recordExecutionAndTransitionStep(
        planId: String, stepId: String, next: String, at: Long,
        executionKey: String, externalExecutionId: String?, status: String,
        sideEffectState: String, errorCode: String?
    ) {
        val changed = compareAndSetStepStatus(planId, stepId, StepStatus.RUNNING.name, next)
        check(changed == 1) { "Step is not RUNNING; execution outcome cannot be committed." }
        val updated = updateActionExecution(executionKey, externalExecutionId, status, sideEffectState, errorCode, at)
        check(updated == 1) { "Started execution journal entry is missing." }
        insertStepEvent(StepEventEntity(
            planId = planId, stepId = stepId, fromStatus = StepStatus.RUNNING.name,
            toStatus = next, occurredAtEpochMillis = at
        ))
    }
}

@Database(
    entities = [TaskEntity::class, PlanEntity::class, PlanStepEntity::class,
        PlanStepDependencyEntity::class, PlanStopConditionEntity::class,
        TaskEventEntity::class, StepEventEntity::class, ActionExecutionEntity::class,
        DocumentSourceEntity::class, DocumentPassageEntity::class, DocumentPassageFtsEntity::class],
    version = 3,
    exportSchema = true
)
abstract class JarvisDatabase : RoomDatabase() {
    abstract fun jarvisDao(): JarvisDao
    abstract fun documentDao(): DocumentDao

    companion object {
        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE TABLE IF NOT EXISTS document_sources (sourceId TEXT NOT NULL, displayName TEXT NOT NULL, mediaType TEXT NOT NULL, byteSize INTEGER NOT NULL, contentSha256 TEXT NOT NULL, importedAtEpochMillis INTEGER NOT NULL, PRIMARY KEY(sourceId))")
                database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_document_sources_contentSha256 ON document_sources(contentSha256)")
                database.execSQL("CREATE TABLE IF NOT EXISTS document_passages (passageId TEXT NOT NULL, sourceId TEXT NOT NULL, pageNumber INTEGER, headingPathJson TEXT NOT NULL, blockIndex INTEGER NOT NULL, ordinal INTEGER NOT NULL, text TEXT NOT NULL, startOffset INTEGER NOT NULL, endOffsetExclusive INTEGER NOT NULL, textSha256 TEXT NOT NULL, PRIMARY KEY(passageId), FOREIGN KEY(sourceId) REFERENCES document_sources(sourceId) ON UPDATE NO ACTION ON DELETE CASCADE)")
                database.execSQL("CREATE INDEX IF NOT EXISTS index_document_passages_sourceId ON document_passages(sourceId)")
                database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_document_passages_sourceId_ordinal ON document_passages(sourceId, ordinal)")
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS document_passages_fts " +
                        "USING fts4(passageId, text, notindexed=passageId, tokenize=unicode61)"
                )
                database.execSQL(
                    "INSERT INTO document_passages_fts(passageId, text) " +
                        "SELECT passageId, text FROM document_passages"
                )
            }
        }

        @Volatile private var instance: JarvisDatabase? = null

        fun getInstance(context: Context): JarvisDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                JarvisDatabase::class.java,
                "jarvis-local.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
        }
    }
}

/** Room adapter; all state changes and their audit events share one DB transaction. */
class RoomTaskRepository(
    private val dao: JarvisDao,
    private val now: () -> Long = System::currentTimeMillis,
    private val stateMachine: TaskStateMachine = TaskStateMachine()
) : TaskRepository {
    override suspend fun create(task: Task): Task {
        dao.createTaskWithEvent(task.toEntity())
        return task
    }

    override suspend fun find(taskId: TaskId): Task? = dao.findTask(taskId.value)?.toDomain()

    override suspend fun savePlan(plan: Plan) {
        val validation = PlanValidator().validate(plan)
        require(validation.valid) { validation.errors.joinToString(" ") }
        val steps = plan.steps.mapIndexed { index, step ->
            PlanStepEntity(plan.id, step.id.value, step.type.name, step.expectedPostcondition, step.status.name, index)
        }
        val dependencies = plan.steps.flatMap { step ->
            step.dependsOn.map { dependency -> PlanStepDependencyEntity(plan.id, step.id.value, dependency.value) }
        }
        val stopConditions = plan.stopConditions.map { PlanStopConditionEntity(plan.id, it) }
        dao.replacePlan(
            PlanEntity(plan.id, plan.taskId.value, plan.version, plan.objective,
                plan.expectedFinalOutcome),
            steps, dependencies, stopConditions
        )
    }

    override suspend fun loadPlan(planId: String): Plan? = dao.findPlan(planId)?.toDomainPlan()

    override suspend fun loadLatestPlan(taskId: TaskId): Plan? =
        dao.findLatestPlan(taskId.value)?.toDomainPlan()

    private suspend fun PlanEntity.toDomainPlan(): Plan {
        val stepEntities = dao.findPlanSteps(planId)
        val dependencies = dao.findDependencies(planId).groupBy { it.stepId }
        val steps = stepEntities.map { step ->
            PlanStep(
                id = StepId(step.stepId),
                type = StepType.valueOf(step.type),
                dependsOn = dependencies[step.stepId].orEmpty().map { StepId(it.dependsOnStepId) }.toSet(),
                expectedPostcondition = step.expectedPostcondition,
                status = StepStatus.valueOf(step.status)
            )
        }
        return Plan(
            id = this.planId, taskId = TaskId(this.taskId), version = this.version,
            objective = this.objective, steps = steps,
            expectedFinalOutcome = this.expectedFinalOutcome,
            stopConditions = dao.findStopConditions(planId).map { it.condition }.toSet()
        )
    }

    override suspend fun transition(taskId: TaskId, expected: TaskStatus, next: TaskStatus) {
        stateMachine.requireTaskTransition(expected, next)
        dao.transitionTaskWithEvent(taskId.value, expected.name, next.name, now())
    }

    override suspend fun transitionStep(planId: String, stepId: StepId, expected: StepStatus, next: StepStatus) {
        stateMachine.requireStepTransition(expected, next)
        dao.transitionStepWithEvent(planId, stepId.value, expected.name, next.name, now())
    }

    private fun Task.toEntity() = TaskEntity(
        id.value, question, status.name, onlineResearchEnabled,
        createdAt.toEpochMilli(), updatedAt.toEpochMilli()
    )

    private fun TaskEntity.toDomain() = Task(
        id = TaskId(taskId), question = question, status = TaskStatus.valueOf(status),
        onlineResearchEnabled = onlineResearchEnabled,
        createdAt = Instant.ofEpochMilli(createdAtEpochMillis),
        updatedAt = Instant.ofEpochMilli(updatedAtEpochMillis)
    )
}


/** Journals action dispatch and outcomes without persisting raw arguments or output content. */
class RoomExecutionJournal(
    private val dao: JarvisDao,
    private val now: () -> Long = System::currentTimeMillis,
    private val stateMachine: TaskStateMachine = TaskStateMachine()
) : ExecutionJournal {
    override suspend fun beforeDispatch(proposal: ActionProposal, actionDigest: String) {
        stateMachine.requireStepTransition(StepStatus.READY, StepStatus.RUNNING)
        val at = now()
        dao.beginExecutionAndTransitionStep(
            planId = proposal.planId,
            stepId = proposal.stepId.value,
            at = at,
            execution = ActionExecutionEntity(
                executionKey = executionKey(proposal, actionDigest),
                taskId = proposal.taskId.value,
                planId = proposal.planId,
                stepId = proposal.stepId.value,
                capabilityId = proposal.capabilityId.value,
                actionDigest = actionDigest,
                externalExecutionId = null,
                status = "STARTED",
                sideEffectState = SideEffectState.UNKNOWN.name,
                errorCode = null,
                startedAtEpochMillis = at,
                recordedAtEpochMillis = null
            )
        )
    }

    override suspend fun recordResult(
        proposal: ActionProposal,
        manifest: CapabilityManifest,
        actionDigest: String,
        result: ExecutionResult
    ) {
        val next = when {
            result.status == ExecutionStatus.REJECTED -> StepStatus.FAILED
            result.sideEffectState == SideEffectState.UNKNOWN -> StepStatus.OUTCOME_UNKNOWN
            manifest.sideEffectClass != SideEffectClass.NONE && result.sideEffectState == SideEffectState.CONFIRMED -> StepStatus.SUCCEEDED_UNVERIFIED
            manifest.sideEffectClass != SideEffectClass.NONE && result.status == ExecutionStatus.SUCCEEDED -> StepStatus.OUTCOME_UNKNOWN
            result.status == ExecutionStatus.TIMED_OUT && result.sideEffectState == SideEffectState.NOT_STARTED -> StepStatus.FAILED
            result.status == ExecutionStatus.TIMED_OUT -> StepStatus.OUTCOME_UNKNOWN
            result.status == ExecutionStatus.FAILED -> StepStatus.FAILED
            result.status == ExecutionStatus.SUCCEEDED -> StepStatus.SUCCEEDED_UNVERIFIED
            else -> StepStatus.OUTCOME_UNKNOWN
        }
        stateMachine.requireStepTransition(StepStatus.RUNNING, next)
        dao.recordExecutionAndTransitionStep(
            planId = proposal.planId,
            stepId = proposal.stepId.value,
            next = next.name,
            at = now(),
            executionKey = executionKey(proposal, actionDigest),
            externalExecutionId = result.executionId.value,
            status = result.status.name,
            sideEffectState = result.sideEffectState.name,
            errorCode = result.errorCode
        )
    }

    private fun executionKey(proposal: ActionProposal, digest: String): String =
        "${proposal.taskId.value}:${proposal.planId}:${proposal.stepId.value}:$digest"
}
