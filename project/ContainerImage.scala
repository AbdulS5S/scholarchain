// The services container image platform, as data. The build-level check
// `checkImagePlatform` (part of `sbt check`) fails unless the services
// Docker build command targets exactly this platform and stays local.
//
// Why linux/amd64: the Fargate api and loader tasks run with
// cpu_architecture = "X86_64" (infra/terraform/modules/compute/main.tf), so the
// image must be amd64 even when it is built on an arm64 host.
//
// Why plain `docker build --platform` and not `dockerBuildxPlatforms`: in
// sbt-native-packager 1.13.0 a non-empty `dockerBuildxPlatforms` makes the
// Docker build run `docker buildx build --platform=... --push`, which pushes to
// a registry. `dockerLocal` must only load the image into the local daemon.
object ContainerImage {

  val platform = "linux/amd64"

  /** Returns the list of violations; empty means the image build is local and linux/amd64. */
  def violations(buildCommand: Seq[String], buildxPlatforms: Seq[String]): Seq[String] = {
    val platforms = buildCommand.sliding(2).collect { case Seq("--platform", p) => p }.toSeq ++
      buildCommand.collect { case s if s.startsWith("--platform=") => s.stripPrefix("--platform=") }
    val platformProblems =
      if (platforms == Seq(platform)) Nil
      else
        Seq(
          s"services Docker build command must set --platform $platform exactly once " +
            s"(found: ${if (platforms.isEmpty) "none" else platforms.mkString(", ")}): " +
            buildCommand.mkString(" ")
        )
    val pushProblems =
      (if (buildxPlatforms.nonEmpty)
         Seq(
           "dockerBuildxPlatforms must stay empty (non-empty means buildx --push): " +
             buildxPlatforms.mkString(", ")
         )
       else Nil) ++
        (if (buildCommand.exists(a => a == "--push" || a.startsWith("--output")))
           Seq(
             "services Docker build command must not push or redirect output: " + buildCommand
               .mkString(" ")
           )
         else Nil)
    platformProblems ++ pushProblems
  }
}
