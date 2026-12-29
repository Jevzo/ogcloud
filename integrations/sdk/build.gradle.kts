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

// What Dokka's pages load for its search and highlighter, which reference/base.ftl leaves out.
val unusedInReference =
    listOf(
        "scripts/main.js",
        "scripts/pages.json",
        "scripts/prism.js",
        "scripts/sourceset_dependencies.js",
        "styles/main.css",
        "styles/prism.css",
        "ui-kit/fonts",
    )

dokka {
    dokkaSourceSets.configureEach {
        includes.from("reference/module.md")
    }
    // The jar on Maven Central is MIT, so OgCloud's own look joins only the copy in the docs (docs/site/scripts).
    pluginsConfiguration.html {
        templatesDir = layout.projectDirectory.dir("reference")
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
