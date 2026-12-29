plugins {
    id("ogcloud.published-library")
    // The public API is dumped to api/sdk.api; a change fails the build until the dump is reviewed (D-0127).
    alias(libs.plugins.binary.compatibility.validator)
}

description = "The OgCloud plugin API for Minecraft servers and proxies"

dependencies {
    // The validator's own ASM cannot read Java 25 classes (D-0066).
    "bcv-rt-jvm-cp"(libs.asm)
    "bcv-rt-jvm-cp"(libs.asm.tree)
}

// What Dokka's pages load for its search and highlighter, which reference/base.ftl leaves out, and its logo.
val unusedInReference =
    listOf(
        "images/logo-icon.svg",
        "scripts/main.js",
        "scripts/pages.json",
        "scripts/prism.js",
        "scripts/sourceset_dependencies.js",
        "styles/logo-styles.css",
        "styles/main.css",
        "styles/prism.css",
        "ui-kit/fonts",
    )

dokka {
    dokkaSourceSets.configureEach {
        includes.from("reference/module.md")
    }
    pluginsConfiguration.html {
        templatesDir = layout.projectDirectory.dir("reference")
        customStyleSheets.from(
            rootDir.resolve("packages/tokens/src/generated/variables.css"),
            "reference/reference.css",
        )
        customAssets.from(rootDir.resolve("packages/ui/src/assets/mascot-256.png"))
    }
}

tasks.dokkaGeneratePublicationHtml {
    val pages = outputDirectory
    val unused = unusedInReference
    doLast {
        unused.forEach { name ->
            pages
                .get()
                .asFile
                .resolve(name)
                .deleteRecursively()
        }
    }
}
