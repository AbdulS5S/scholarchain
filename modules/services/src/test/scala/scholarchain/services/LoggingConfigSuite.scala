package scholarchain.services

import ch.qos.logback.classic.encoder.PatternLayoutEncoder
import ch.qos.logback.classic.joran.JoranConfigurator
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.{BasicConfigurator, Level, Logger, LoggerContext}
import ch.qos.logback.core.read.ListAppender
import ch.qos.logback.core.status.Status
import ch.qos.logback.core.ConsoleAppender
import org.slf4j.Logger.ROOT_LOGGER_NAME

import scala.jdk.CollectionConverters.*

/** The services image (API and loader task) logs through `src/main/resources/logback.xml`. Without
  * it, logback falls back to a console appender at DEBUG, and the AWS SDK v2 request and signer
  * loggers write canonical requests including `x-amz-security-token` to CloudWatch. These tests
  * load the shipped resource into a fresh, isolated `LoggerContext`, so they do not depend on the
  * test JVM's own logging state. Every token string here is a fake placeholder.
  */
class LoggingConfigSuite extends munit.FunSuite:
  private val FakeToken = "x-amz-security-token:FAKE-TOKEN-not-a-secret"
  private val Signer = "software.amazon.awssdk.http.auth.aws.internal.signer.DefaultV4RequestSigner"

  private val awsLoggers = List(
    "software.amazon.awssdk",
    "software.amazon.awssdk.request",
    "software.amazon.awssdk.http",
    "software.amazon.awssdk.auth",
    "software.amazon.awssdk.http.auth",
    "software.amazon.awssdk.core.interceptor",
    Signer,
    "org.apache.http",
    "org.apache.http.headers",
    "org.apache.http.wire",
    "io.netty"
  )

  private def shipped(): LoggerContext =
    val url = getClass.getResource("/logback.xml")
    assert(url != null, "logback.xml is missing from the services runtime classpath")
    val ctx = LoggerContext()
    val jc = JoranConfigurator()
    jc.setContext(ctx)
    jc.doConfigure(url)
    val problems = ctx.getStatusManager.getCopyOfStatusList.asScala
      .filter(_.getLevel >= Status.WARN)
      .map(_.getMessage)
    assertEquals(problems.toList, Nil, "logback.xml produced configuration warnings or errors")
    ctx

  private def capture(ctx: LoggerContext): ListAppender[ILoggingEvent] =
    val list = ListAppender[ILoggingEvent]()
    list.setContext(ctx)
    list.start()
    ctx.getLogger(ROOT_LOGGER_NAME).addAppender(list)
    list

  test("root is INFO and scholarchain loggers stay at INFO") {
    val ctx = shipped()
    assertEquals(ctx.getLogger(ROOT_LOGGER_NAME).getEffectiveLevel, Level.INFO)
    assertEquals(ctx.getLogger("scholarchain").getEffectiveLevel, Level.INFO)
    assertEquals(ctx.getLogger("scholarchain.services.Main").getEffectiveLevel, Level.INFO)
    assertEquals(ctx.getLogger(classOf[Router]).getEffectiveLevel, Level.INFO)
    ctx.stop()
  }

  test("AWS SDK, signer, HTTP client and netty loggers are WARN or higher") {
    val ctx = shipped()
    awsLoggers.foreach { name =>
      val lvl = ctx.getLogger(name).getEffectiveLevel
      assert(lvl.isGreaterOrEqual(Level.WARN), s"$name effective level is $lvl")
    }
    ctx.stop()
  }

  test("a DEBUG or INFO event carrying a fake session token on AWS loggers is not emitted") {
    val ctx = shipped()
    val list = capture(ctx)
    List("software.amazon.awssdk.request", Signer, "software.amazon.awssdk.http.auth").foreach {
      name =>
        val l = ctx.getLogger(name)
        l.debug("Received successful response: canonical request {}", FakeToken)
        l.info("signed headers {}", FakeToken)
        l.trace("wire {}", FakeToken)
    }
    assertEquals(list.list.asScala.map(_.getFormattedMessage).toList, Nil)
    // A real problem on an AWS logger is still visible.
    ctx.getLogger("software.amazon.awssdk.request").warn("retrying request status=503")
    assertEquals(list.list.size, 1)
    ctx.stop()
  }

  test("scholarchain INFO logs are still emitted") {
    val ctx = shipped()
    val list = capture(ctx)
    ctx.getLogger("scholarchain.services.Main").info("loader started run={}", "run:fixture")
    ctx.getLogger("scholarchain.services.Main").debug("noise")
    assertEquals(
      list.list.asScala.map(_.getFormattedMessage).toList,
      List("loader started run=run:fixture")
    )
    ctx.stop()
  }

  test("the console appender writes to stdout with a pattern that prints no MDC") {
    val ctx = shipped()
    val appenders = ctx.getLogger(ROOT_LOGGER_NAME).iteratorForAppenders().asScala.toList
    assert(appenders.nonEmpty, "root has no appender")
    appenders.foreach {
      case c: ConsoleAppender[?] =>
        assertEquals(c.getTarget, "System.out")
        c.getEncoder match
          case p: PatternLayoutEncoder =>
            val pat = p.getPattern
            assert(!pat.contains("%X") && !pat.contains("%mdc"), s"pattern prints MDC: $pat")
          case other => fail(s"unexpected encoder ${other.getClass.getName}")
      case other => fail(s"unexpected appender ${other.getClass.getName}")
    }
    ctx.stop()
  }

  test("control: logback's default configuration would emit the fake token at DEBUG") {
    // Documents the leak this configuration closes: with no logback.xml, logback uses
    // BasicConfigurator (console, root DEBUG), so the SDK request logger's DEBUG output appears.
    val ctx = LoggerContext()
    val basic = BasicConfigurator()
    basic.setContext(ctx)
    basic.configure(ctx)
    val list = capture(ctx)
    val l: Logger = ctx.getLogger("software.amazon.awssdk.request")
    assertEquals(l.getEffectiveLevel, Level.DEBUG)
    l.debug("canonical request {}", FakeToken)
    assert(list.list.asScala.exists(_.getFormattedMessage.contains("FAKE-TOKEN-not-a-secret")))
    ctx.stop()
  }
