// Ki.Boa-JVM/settings.gradle.kts

rootProject.name = "Ki.Boa-JVM"

// Composite builds — same approach as Ki.KS-JVM.
// These expect Ki.Core-JVM and Ki.KD-JVM to be checked out as sibling
// directories next to this project:
//
//   kixi/
//   ├── Ki.Core-JVM/
//   ├── Ki.KD-JVM/
//   ├── Ki.KS-JVM/
//   └── Ki.Boa-JVM/   <-- you are here
//
// When present, the `api("io.kixi:Ki.Core-JVM:...")` / `Ki.KD-JVM`
// dependencies in build.gradle.kts are substituted by these local builds.
includeBuild("../Ki.Core-JVM")
includeBuild("../Ki.KD-JVM")
