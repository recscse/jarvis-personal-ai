plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { jvmToolchain(21) }

dependencies {
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}

tasks.test { useJUnitPlatform() }

// Writes the single tool list used by training, evaluation and model prompts (docs/SPECIALIST_MODELS_SPEC.md §3.1).
// The committed golden copy in src/test/resources/tool-schema is checked by ToolSchemaExporterTest.
tasks.register<JavaExec>("exportToolSchema") {
    group = "jarvis"
    description = "Exports the JARVIS tool schema to build/tool-schema/jarvis-tools-v1.json"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.jarvis.core.tools.ToolSchemaExportMain")
    args(layout.buildDirectory.file("tool-schema/jarvis-tools-v1.json").get().asFile.path)
}

// Writes random-weight phone-info .jmm files at the full v1 size, for timing load/generation on the phone before any
// trained model exists (docs/SPECIALIST_MODELS_SPEC.md §6.4). Output stays in build/; never commit .jmm files.
tasks.register<JavaExec>("writeBenchmarkMicroModel") {
    group = "jarvis"
    description = "Writes build/micro/phone-info-benchmark-{f32,int8}.jmm"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.jarvis.core.micro.BenchmarkMicroModelMain")
    args(layout.buildDirectory.dir("micro").get().asFile.path)
}

// Training workflow helpers (training/README.md). They run the app's own runtime, parser and rule router on local files.
//   ./gradlew :core:microPredict -Pmode=rules -Pcases=cases.jsonl -Ppredictions=rules.jsonl
//   ./gradlew :core:microPredict -Pmode=micro -Pcases=cases.jsonl -Ppredictions=micro.jsonl -Pmodel=phone-info.jmm
//     (add -Pconstrained=false to decode without the tool-call grammar, for comparison)
//   ./gradlew :core:verifyMicroModel -Pmodel=phone-info.jmm -Pfixture=phone-info.golden.json
// Relative paths are resolved against the repository root.
fun cliValue(name: String): String? = providers.gradleProperty(name).orNull
fun prop(name: String): String? = cliValue(name)?.let { rootProject.file(it).absolutePath }

tasks.register<JavaExec>("microPredict") {
    group = "jarvis"
    description = "Writes predictions for a cases.jsonl file with the rule router or a .jmm micro-model"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.jarvis.core.micro.MicroPredictMain")
    args(listOfNotNull(
        cliValue("mode") ?: "rules",
        prop("cases") ?: "missing-cases.jsonl",
        prop("predictions") ?: "missing-predictions.jsonl",
        prop("model"),
        cliValue("now")?.let { "now=$it" },
        cliValue("constrained")?.let { "constrained=$it" },
    ))
}

tasks.register<JavaExec>("verifyMicroModel") {
    group = "jarvis"
    description = "Checks that the Kotlin runtime reproduces an exported model's PyTorch logits to 1e-4"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.jarvis.core.micro.VerifyMicroModelMain")
    args(listOfNotNull(prop("model") ?: "missing-model.jmm", prop("fixture") ?: "missing-fixture.json"))
}
