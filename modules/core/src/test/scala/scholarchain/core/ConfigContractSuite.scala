package scholarchain.core

import scholarchain.core.config.*

class ConfigContractSuite extends munit.FunSuite:

  private val reference: String =
    ConfigLoader.readReference().fold(e => throw new AssertionError(e.mkString), s => s)

  private def load(env: Map[String, String] = Map.empty, file: Option[String] = None) =
    ConfigLoader.loadFromText(env, reference, file)

  test("defaults load from scholarchain-reference.conf, not a generic reference.conf") {
    assertEquals(ConfigLoader.ReferenceResource, "scholarchain-reference.conf")
    assert(getClass.getClassLoader.getResource("scholarchain-reference.conf") != null)
  }

  test("scholarchain-reference.conf loads with placeholder defaults") {
    val cfg = load().fold(e => fail(e.mkString("; ")), c => c)
    assertEquals(cfg.configVersion, 1)
    assertEquals(cfg.secrets.llmApiKeySecretName, ConfigLoader.LocalPlaceholder)
    assert(cfg.storage.rawBucket.contains("local-placeholder"))
    assert(ConfigLoader.load(Map.empty, None).isRight)
  }

  test("env key mapping is SCHOLARCHAIN_ + upper snake case") {
    assertEquals(ConfigLoader.envKey("storage.rawBucket"), "SCHOLARCHAIN_STORAGE_RAW_BUCKET")
    assertEquals(ConfigLoader.envKey("configVersion"), "SCHOLARCHAIN_CONFIG_VERSION")
  }

  test("precedence: env > explicit file > scholarchain-reference.conf") {
    val file =
      Some("storage.rawBucket = \"scholarchain-file-placeholder\" # from file\nbridge.topK = 7")
    val fromFile = load(file = file).fold(e => fail(e.mkString), c => c)
    assertEquals(fromFile.storage.rawBucket, "scholarchain-file-placeholder")
    assertEquals(fromFile.bridge.topK, 7)
    assertEquals(fromFile.bridge.minDegree, 2)
    val env = Map("SCHOLARCHAIN_STORAGE_RAW_BUCKET" -> "scholarchain-env-placeholder")
    val fromEnv = load(env, file).fold(e => fail(e.mkString), c => c)
    assertEquals(fromEnv.storage.rawBucket, "scholarchain-env-placeholder")
    assertEquals(fromEnv.bridge.topK, 7)
  }

  test("unsupported configVersion is rejected") {
    val res = load(Map("SCHOLARCHAIN_CONFIG_VERSION" -> "2"))
    assert(res.left.exists(_.exists(_.contains("configVersion: unsupported 2"))), res)
  }

  test("all errors are collected and reported together") {
    val env = Map(
      "SCHOLARCHAIN_BRIDGE_TOP_K" -> "many",
      "SCHOLARCHAIN_ENTITY_RESOLUTION_MATCH_THRESHOLD" -> "abc",
      "SCHOLARCHAIN_AWS_REGION" -> " "
    )
    val errors = load(env, Some("unknown.key = 1")).left.getOrElse(Nil)
    assert(errors.exists(_.contains("bridge.topK: expected integer")), errors)
    assert(errors.exists(_.contains("entityResolution.matchThreshold: expected number")), errors)
    assert(errors.exists(_.contains("aws.region: must not be empty")), errors)
    assert(errors.exists(_.contains("unknown key 'unknown.key'")), errors)
  }

  test("semantic validation: thresholds, windows, buckets, credential references") {
    def errs(env: (String, String)*) = load(env.toMap).left.getOrElse(Nil)
    val refKey = ConfigLoader.envKey("secrets.llmApiKeySecretName")
    assert(
      errs("SCHOLARCHAIN_ENTITY_RESOLUTION_MATCH_THRESHOLD" -> "1.2").exists(_.contains("[0,1]"))
    )
    assert(
      errs("SCHOLARCHAIN_GRAPH_WINDOW_START_YEAR" -> "2030").exists(_.contains("windowStartYear"))
    )
    assert(errs("SCHOLARCHAIN_STORAGE_RAW_BUCKET" -> "Bad_Bucket").exists(_.contains("bucket")))
    assert(errs(refKey -> "plain-value").nonEmpty)
    assert(load(Map(refKey -> "scholarchain/dev/llm-key")).isRight)
  }

  test("parser rejects unsupported HOCON syntax") {
    assert(ConfParser.parse("a { b = 1 }", "t").isLeft)
    assert(ConfParser.parse("a = [1, 2]", "t").isLeft)
    assert(ConfParser.parse("a = ${b}", "t").isLeft)
    assert(ConfParser.parse("a = \"unterminated", "t").isLeft)
    assertEquals(
      ConfParser.parse("# c\na.b = \"x \\\"q\\\" # not comment\" # c\nc = 3 # trailing", "t"),
      Right(Map("a.b" -> "x \"q\" # not comment", "c" -> "3"))
    )
  }
