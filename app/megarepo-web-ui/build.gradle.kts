plugins {
    `java-library`
}

// ── Frontend Build Integration ─────────────────────────────────────────
// Builds the React frontend with Vite and puts the output into the jar as static resources.
// It is not checked in: without these tasks there is no web UI, and everything else works.
// For development, use `cd frontend && pnpm run dev` with Vite's proxy.

val frontendDir = project.file("frontend")
val frontendDist = frontendDir.resolve("dist")
val generatedResources = layout.buildDirectory.dir("generated/frontend")

val npmInstall = tasks.register<Exec>("npmInstall") {
    workingDir = frontendDir
    commandLine("pnpm", "install")
    inputs.file(frontendDir.resolve("package.json"))
    inputs.file(frontendDir.resolve("pnpm-lock.yaml"))
    outputs.dir(frontendDir.resolve("node_modules"))
}

val frontendBuild = tasks.register<Exec>("frontendBuild") {
    dependsOn(npmInstall)
    workingDir = frontendDir
    commandLine("pnpm", "run", "build")
    inputs.dir(frontendDir.resolve("src"))
    inputs.dir(frontendDir.resolve("public"))
    inputs.file(frontendDir.resolve("index.html"))
    inputs.file(frontendDir.resolve("vite.config.ts"))
    inputs.file(frontendDir.resolve("tsconfig.json"))
    outputs.dir(frontendDist)
}

// Sync, not Copy: files of earlier builds have other names and would pile up in the jar.
val copyFrontend = tasks.register<Sync>("copyFrontend") {
    dependsOn(frontendBuild)
    from(frontendDist)
    into(generatedResources.map { it.dir("static") })
}

sourceSets.main {
    resources.srcDir(generatedResources)
}

tasks.named("processResources") {
    dependsOn(copyFrontend)
}
