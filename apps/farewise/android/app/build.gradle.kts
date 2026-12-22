plugins { id("com.android.application") }

android {
    namespace = "com.farewise.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.farewise.app"
        minSdk = 26
        targetSdk = 35
        // Cloud builds number themselves, so each one installs over the last.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.plus(100)
        versionCode = build ?: 3
        versionName = if (build != null) "1.2 (build $build)" else "1.2 (local)"
    }
    // Where the app looks for a newer build. The cloud test points this at a pretend release.
    val releaseApi = providers.gradleProperty("releaseApi").getOrElse("https://api.github.com/repos/KSVasanth104/KSVasanth104/releases/tags/farewise-latest")
    defaultConfig { buildConfigField("String", "RELEASE_API", "\"$releaseApi\"") }
    buildFeatures { buildConfig = true }
    // The cloud build keeps its key in GitHub's build cache, never in this public repository.
    val key = rootProject.file("signing/farewise.jks")
    signingConfigs {
        create("farewise") { storeFile = key; storePassword = "farewise-sideload"; keyAlias = "farewise"; keyPassword = "farewise-sideload" }
    }
    buildTypes {
        release { signingConfig = signingConfigs.getByName(if (key.exists()) "farewise" else "debug") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

// The app is the web page in ../../ : copy it in, so there is only one version of the code.
abstract class CopyWeb : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val web: ConfigurableFileCollection
    @get:Internal abstract val root: DirectoryProperty
    @get:OutputDirectory abstract val out: DirectoryProperty
    @TaskAction fun run() {
        val to = out.get().asFile
        to.deleteRecursively()
        web.files.forEach { it.copyTo(File(to, "web/" + it.relativeTo(root.get().asFile).invariantSeparatorsPath), overwrite = true) }
    }
}
val webRoot = rootProject.layout.projectDirectory.dir("..")
val copyWeb = tasks.register<CopyWeb>("copyWeb") {
    root.set(webRoot)
    web.from(webRoot.file("index.html"), webRoot.dir("src").asFileTree, webRoot.dir("vendor").asFileTree)
}
androidComponents { onVariants { it.sources.assets?.addGeneratedSourceDirectory(copyWeb, CopyWeb::out) } }
