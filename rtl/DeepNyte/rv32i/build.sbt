ThisBuild / scalaVersion := "2.13.18"
val chiselVersion = "7.15.0"
name := "deepnyte-rv32i"
libraryDependencies ++= Seq(
  "org.chipsalliance" %% "chisel" % chiselVersion,
  "org.scalatest" %% "scalatest" % "3.2.16" % Test
)
addCompilerPlugin("org.chipsalliance" % "chisel-plugin" % chiselVersion cross CrossVersion.full)
scalacOptions ++= Seq("-language:reflectiveCalls", "-deprecation", "-feature")
Test / parallelExecution := false

// Use Chapter 19's public sources in place. Keep the pinned teaching build independent.
Compile / unmanagedSources ++= {
  val repo = baseDirectory.value.getParentFile.getParentFile.getParentFile
  val src = repo / "textbook" / "rv32i" / "src" / "main" / "scala" / "scabook" / "riscv"
  val duo = repo / "rtl" / "DuoIssueNyte" / "rv32i" / "src" / "main" / "scala" / "scabook" / "riscv"
  Seq(src.getParentFile / "multipliers" / "PipelinedMultiplier.scala") ++
    Seq("RiscvConstants", "RiscvDecoder", "RiscvImmGen", "RiscvALU").map(n => src / (n + ".scala")) ++
    Seq("Scalar", "RiscvSuperscalar2Way", "SlicedExecute").map(n => duo / (n + ".scala"))
}

val specu = settingKey[File]("Shared two-wide sources")
specu := baseDirectory.value.getParentFile.getParentFile / "SpecuNyte" / "rv32i" / "src"
Compile / unmanagedSources += specu.value / "main/scala/scabook/riscv/RiscvSpeculative.scala"
Test / unmanagedSources += specu.value / "test/scala/scabook/riscv/SpeculationSpec.scala"

// Opt-in so the historical generators need no extra checkout or dependency.
Compile / unmanagedSources ++= {
  val deep = baseDirectory.value
  val summit = deep.getParentFile.getParentFile / "SummitNyte" / "rv64gc"
  val hf = sys.env.get("HARD_FLOAT").map(file).getOrElse(summit / "target" / "hardfloat")
  val src = summit / "src/main/scala/scabook/riscv"
  if (!sys.props.get("deep.fp").contains("true")) Seq.empty
  else {
    val library = hf / "hardfloat/src/main/scala"
    require(library.isDirectory, "Run SummitNyte prepare.py or set HARD_FLOAT")
    (library ** "*.scala").get ++ (deep / "src/fp/scala" ** "*.scala").get ++
      Seq("Integer", "Floating", "FmaPipe").map(n => src / (n + ".scala"))
  }
}
