ThisBuild / scalaVersion := "2.13.18"
val chiselVersion = "7.15.0"
name := "vectornyte"
libraryDependencies ++= Seq(
  "org.chipsalliance" %% "chisel" % chiselVersion,
  "org.scalatest" %% "scalatest" % "3.2.16" % Test
)
addCompilerPlugin("org.chipsalliance" % "chisel-plugin" % chiselVersion cross CrossVersion.full)
scalacOptions ++= Seq("-language:reflectiveCalls", "-deprecation", "-feature")

// Compile just the public scalar blocks used by One with this project's Chisel pin.
// The independent rtl build and its release/tool versions remain untouched.
Compile / unmanagedSources ++= {
  val library = baseDirectory.value.getParentFile.getParentFile / "rtl" / "library" / "src" / "main" / "scala"
  Seq(
    library / "Decoders" / "RV32IDecode.scala",
    library / "ALUs" / "ALU32.scala",
    library / "RegFiles" / "RegFileMTMem.scala",
    library / "RegFiles" / "RegFile2R1WMem.scala",
    library / "LoadUnit" / "LoadUnit.scala",
    library / "StoreUnit" / "StoreUnit.scala"
  )
}
