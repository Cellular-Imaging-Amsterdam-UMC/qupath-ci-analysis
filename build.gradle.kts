plugins {
    java
}

group = "nl.amsterdamumc"
version = file("version.txt").readText().trim()

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

repositories {
    mavenCentral()
    maven("https://maven.scijava.org/content/repositories/releases")
}

val qupathAppDir = providers.gradleProperty("qupathAppDir")
dependencies {
    if (qupathAppDir.isPresent) {
        compileOnly(fileTree(qupathAppDir.get()) { include("*.jar") })
    } else {
        compileOnly("io.github.qupath:qupath-gui-fx:0.7.0")
        compileOnly("io.github.qupath:qupath-extension-bioformats:0.7.0")
        compileOnly("com.google.code.gson:gson:2.13.2")
        compileOnly("net.java.dev.jna:jna:5.17.0")
        compileOnly("org.fxmisc.richtext:richtextfx:0.11.7")
        compileOnly("org.jfree:org.jfree.svg:5.0.6")
        compileOnly("org.slf4j:slf4j-api:2.0.17")
        for (module in listOf("base", "graphics", "controls", "swing")) {
            compileOnly("org.openjfx:javafx-$module:25.0.2:linux")
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.jar {
    manifest.attributes(
        "Automatic-Module-Name" to "nl.amsterdamumc.qupath.extension.cianalysis",
        "Implementation-Version" to project.version
    )
    from("LICENSE") { into("META-INF/licenses/cianalysis") }
}
