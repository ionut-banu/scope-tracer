// Plain Java module: the JSON wire-format model and parser, with zero IntelliJ Platform
// dependency. Kept separate from the root plugin module so its tests run as ordinary JUnit —
// the org.jetbrains.intellij.platform Gradle plugin instruments the `test` task of any module
// it's applied to (custom system classloader, sandbox classpath) even without explicitly
// requesting an IDE test framework, which breaks plain unit tests. See root build.gradle.kts.
plugins { `java-library` }

val gsonVersion = providers.gradleProperty("gsonVersion").get()

// Same as the root module: a JDK 27 toolchain compiling for Java 25, the JBR of 2026.3.
java { toolchain { languageVersion = JavaLanguageVersion.of(27) } }

tasks.withType<JavaCompile>().configureEach { options.release = 25 }

repositories { mavenCentral() }

dependencies {
  // Gson ships inside the IntelliJ Platform itself; compileOnly avoids bundling a second copy
  // into the plugin jar (which would risk classloader conflicts with the IDE's own copy).
  compileOnly("com.google.code.gson:gson:$gsonVersion")
  testImplementation("com.google.code.gson:gson:$gsonVersion")
  testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
  testImplementation("org.assertj:assertj-core:3.27.7")
  testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The analyzer's golden JSON for its fixture recordings (#94), read in place by
// AnalyzerJsonContractTest: one copy, checked byte for byte by the analyzer's
// TraceModelJsonContractTest in `mvn verify`. Declared as an input so a changed golden reruns the
// test instead of leaving it UP-TO-DATE.
val contractGoldens =
    layout.projectDirectory.dir("../../scope-tracer-analyzer/src/test/resources/contract")

// The committed gallery reports the Timeline click test (#235) loads in headless Chrome: real
// analyzer output, checked up to date by CI's gallery step. An input, so a regenerated report
// reruns the test.
val galleryReports = layout.projectDirectory.dir("../../docs/gallery/reports")

// The example report, the only committed one with a strip of runs (2 to 12 runs): the click test
// and the tests of "Show Run in Timeline" (#445) read it.
val exampleReport = layout.projectDirectory.file("../../docs/example/order-processing-report.html")

tasks.test {
  useJUnitPlatform()
  inputs
      .dir(galleryReports)
      .withPropertyName("galleryReports")
      .withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("scopetracer.gallery", galleryReports.asFile.absolutePath)
  inputs
      .file(exampleReport)
      .withPropertyName("exampleReport")
      .withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("scopetracer.exampleReport", exampleReport.asFile.absolutePath)
  inputs
      .dir(contractGoldens)
      .withPropertyName("contractGoldens")
      .withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("scopetracer.contractGoldens", contractGoldens.asFile.absolutePath)
}
