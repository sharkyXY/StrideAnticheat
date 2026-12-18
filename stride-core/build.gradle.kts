plugins {
    `java-library`
}

dependencies {
    api(project(":stride-api"))

    implementation("org.yaml:snakeyaml:2.7")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.zaxxer:HikariCP:7.1.0")
    implementation("org.xerial:sqlite-jdbc:3.55.0.0")
    implementation("org.mariadb.jdbc:mariadb-java-client:4.0.0")
    implementation("io.lettuce:lettuce-core:7.9.0.RELEASE") {
        exclude(group = "io.netty")
    }
    implementation("com.microsoft.onnxruntime:onnxruntime:1.20.0")
    implementation("org.slf4j:slf4j-api:2.0.16")

    compileOnly("org.jetbrains:annotations:26.0.1")
}
