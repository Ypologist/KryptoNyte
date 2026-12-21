ThisBuild / scalaVersion := "2.13.18"
val chiselVersion = "7.15.0"
name := "kryptonyte-textbook-rv32i"
libraryDependencies ++= Seq(
  "org.chipsalliance" %% "chisel" % chiselVersion,
  "org.scalatest" %% "scalatest" % "3.2.16" % Test
)
addCompilerPlugin("org.chipsalliance" % "chisel-plugin" % chiselVersion cross CrossVersion.full)
Compile / unmanagedSourceDirectories += baseDirectory.value / "generators"
Compile / run / fork := true
scalacOptions ++= Seq("-language:reflectiveCalls", "-deprecation", "-feature", "-Xcheckinit", "-Ymacro-annotations")
Test / parallelExecution := false
