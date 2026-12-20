pluginManagement {
    repositories {
        google {
            content { excludeGroup("com.google.devtools.ksp") }
        }
        mavenCentral()
        gradlePluginPortal {
            content { excludeGroup("com.google.devtools.ksp") }
        }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "InventoryCount"
include(":app")
