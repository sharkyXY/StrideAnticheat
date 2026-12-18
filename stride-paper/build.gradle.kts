plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

dependencies {
    implementation(project(":stride-api"))
    implementation(project(":stride-core"))

    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    compileOnly("com.github.retrooper:packetevents-spigot:2.15.1")
    compileOnly("org.jetbrains:annotations:26.0.1")
}

tasks.processResources {
    filesMatching("paper-plugin.yml") {
        expand("version" to project.version)
    }
}

tasks.shadowJar {
    archiveBaseName.set("StrideAnticheat")
    archiveClassifier.set("")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    filesMatching("META-INF/services/**") {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")

    // Relocate pure-Java libs to avoid conflicts with other plugins; never relocate org.sqlite, ai.onnxruntime, or Paper/Netty classes.
    relocate("org.yaml.snakeyaml", "com.stride.anticheat.libs.snakeyaml")
    relocate("com.zaxxer.hikari", "com.stride.anticheat.libs.hikari")
    relocate("io.lettuce", "com.stride.anticheat.libs.lettuce")
    relocate("reactor", "com.stride.anticheat.libs.reactor")
    relocate("org.reactivestreams", "com.stride.anticheat.libs.reactivestreams")
    relocate("org.mariadb.jdbc", "com.stride.anticheat.libs.mariadb")
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
