ThisBuild / scalaVersion := "2.13.18"
val chiselVersion = "7.15.0"
name := "summitnyte-rv64gc"
libraryDependencies ++= Seq(
  "org.chipsalliance" %% "chisel" % chiselVersion,
  "org.scalatest" %% "scalatest" % "3.2.16" % Test
)
addCompilerPlugin("org.chipsalliance" % "chisel-plugin" % chiselVersion cross CrossVersion.full)
scalacOptions ++= Seq("-language:reflectiveCalls", "-deprecation", "-feature")

// Public Chisel arithmetic, pinned independently of the RV32 teaching snapshot.
Compile / unmanagedSourceDirectories += {
  val hf = sys.env.get("HARD_FLOAT").map(file).getOrElse(baseDirectory.value / "target" / "hardfloat")
  val sources = hf / "hardfloat" / "src" / "main" / "scala"
  require(sources.isDirectory, "Run python3 prepare.py or set HARD_FLOAT to the pinned Berkeley HardFloat checkout")
  sources
}
