pluginManagement { repositories { maven { url = uri("/home/hatch/workspace/car-remote/local-maven") }; maven { url = uri("/home/hatch/workspace/toolchain/local-maven") }; google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { maven { url = uri("/home/hatch/workspace/car-remote/local-maven") }; maven { url = uri("/home/hatch/workspace/toolchain/local-maven") }; google(); mavenCentral() } }
rootProject.name = "CarRemote"
include(":app", ":wear")
