package org.scastie.metals

import scala.jdk.CollectionConverters._

import cats.effect.implicits.*
import cats.effect.IO
import cats.syntax.all._
import com.evolutiongaming.scache.Cache
import org.scastie.api._
import org.scastie.api.{ScalaDependency, ScalaTarget}
import org.scastie.buildinfo.BuildInfo
import munit.Assertions
import munit.CatsEffectAssertions
import org.eclipse.lsp4j.MarkupContent
import org.http4s._
import JavaConverters._
import cats.data.EitherT
import cats.data.OptionT

object TestUtils extends Assertions with CatsEffectAssertions {
  val cache  = Cache.empty[IO, (String, ScastieMetalsOptions), ScastiePresentationCompiler]
  val server = ScastieMetalsImpl.instance(cache)

  type DependencyForVersion = ScalaTarget => ScalaDependency

  val testTargets =
    List(BuildInfo.latestLTS, BuildInfo.stableLTS, BuildInfo.latestNext).map(Scala3.apply) ++
      List(BuildInfo.latest213, BuildInfo.latest212).map(Scala2.apply) :+ Scala3("3.8.0-RC1") // First RawPresentationCompiler

  val unsupportedVersions = List(BuildInfo.latest211, BuildInfo.latest210).map(Scala2.apply)

  private def testCode(code: String, isWorksheet: Boolean): ScastieOffsetParams = {
    val offset = code.indexOfSlice("@@")
    ScastieOffsetParams(code.filter(_ != '@'), offset, isWorksheet)
  }

  private def createRequest(
    scalaTarget: ScalaTarget,
    dependencies: Set[DependencyForVersion],
    code: String,
    isWorksheet: Boolean = false
  ): LSPRequestDTO =
    val offsetParamsComplete = testCode(code, isWorksheet)
    val dependencies0        = dependencies.map(_.apply(scalaTarget))
    LSPRequestDTO(ScastieMetalsOptions(dependencies0, scalaTarget), offsetParamsComplete, Some("test-user"))

  private object SemVer:
    def unapply(version: String): Option[(Int, Int, Int)] =
      version.split("[.-]").take(3).map(_.toIntOption) match
        case Array(Some(major), Some(minor), Some(patch)) => Some((major, minor, patch))
        case _                                            => None

  /**
   * Phrase used by the standard library `println` scaladoc of `scalaTarget` for what is printed.
   *
   * scala-library 3.9.1 and 3.10.1 replaced "a newline character" with "a line separator";
   * Scala 2 and older Scala 3 versions keep the old wording.
   *
   * @param scalaTarget target whose standard library documentation is served
   * @return "a line separator" for 3.9.1+, 3.10.1+ and 3.11+, "a newline character" otherwise
   */
  def printlnNewline(scalaTarget: ScalaTarget): String =
    scalaTarget.scalaVersion match
      case SemVer(3, 9 | 10, patch) if patch >= 1 => "a line separator"
      case SemVer(3, minor, _) if minor >= 11     => "a line separator"
      case _                                      => "a newline character"

  def forEachTarget[A](expected: ScalaTarget => A, targets: List[ScalaTarget] = testTargets): Map[String, A] =
    targets.map(target => target.scalaVersion -> expected(target)).toMap

  def getCompat[A](scalaTarget: ScalaTarget, compat: Map[String, A], default: A): A =
    val binaryScalaVersion = scalaTarget.binaryScalaVersion
    val majorVersion       = binaryScalaVersion.split('.').headOption
    if (compat.contains(scalaTarget.scalaVersion)) then compat(scalaTarget.scalaVersion)
    else if (compat.keys.exists(_ == binaryScalaVersion)) then compat(binaryScalaVersion)
    else if (majorVersion.forall(v => compat.keys.exists(_ == v))) compat(majorVersion.get)
    else default

  def testCompletion(
    testTargets: List[ScalaTarget] = testTargets,
    dependencies: Set[DependencyForVersion] = Set(),
    code: String = "",
    expected: Either[FailureType, Set[String]] = Right(Set()),
    compat: Map[String, Either[FailureType, Set[String]]] = Map(),
    isWorksheet: Boolean = false,
  ): IO[List[Unit]] = testTargets.traverse(scalaTarget =>
    val request = createRequest(scalaTarget, dependencies, code, isWorksheet)
    val comp    = server.complete(request).map(_.items.map(item => s"${item.label} ${item.detail}").toSet).value
    assertIO(comp, getCompat(scalaTarget, compat, expected), Left(NoResult(s"Failed for target $scalaTarget")))
  )

  def testCompletionEdit(
    testTargets: List[ScalaTarget] = testTargets,
    dependencies: Set[DependencyForVersion] = Set(),
    code: String,
    expectedCode: String,
    isWorksheet: Boolean,
  ): IO[List[Unit]] = testTargets.traverse(scalaTarget =>
    val request = createRequest(scalaTarget, dependencies, code, isWorksheet)
    val newText = server.complete(request).map(_.items.head).map { completionDTO =>
      val editRange = completionDTO.instructions.editRange
      val offset = code.linesWithSeparators.take(editRange.startLine - 1).map(_.length).sum + editRange.startChar
      request.offsetParams.content.patch(offset, completionDTO.instructions.text, editRange.endChar - editRange.startChar)
    }
    assertIO(newText.value, expectedCode.asRight[FailureType], Left(NoResult(s"Failed for target $scalaTarget")))
  )

  def testHover(
    testTargets: List[ScalaTarget] = testTargets,
    dependencies: Set[DependencyForVersion] = Set(),
    code: String = "",
    expected: Either[FailureType, MarkupContent] = Right(MarkupContent()),
    compat: Map[String, Either[FailureType, MarkupContent]] = Map()
  ): IO[List[Unit]] = testTargets.traverse(scalaTarget =>
    val request = createRequest(scalaTarget, dependencies, code)
    val comp    = server.hover(request).map(_.getContents().getRight()).value
    assertIO(comp, getCompat(scalaTarget, compat, expected), Left(NoResult(s"Failed for target $scalaTarget")))
  )

  case class TestSignatureHelp(label: String, doc: String)

  def testSignatureHelp(
    testTargets: List[ScalaTarget] = testTargets,
    dependencies: Set[DependencyForVersion] = Set(),
    code: String = "",
    expected: Either[FailureType, Set[TestSignatureHelp]] = Right(Set()),
    compat: Map[String, Either[FailureType, Set[TestSignatureHelp]]] = Map()
  ): IO[List[Unit]] = testTargets.traverse(scalaTarget =>
    val request = createRequest(scalaTarget, dependencies, code)
    val comp = server
      .signatureHelp(request)
      .map(
        _.getSignatures.asScala
          .map(signature =>
            TestSignatureHelp(signature.getLabel, signature.getDocumentation().asScala.map(_.getValue).merge)
          )
          .toSet
      )
      .value
    assertIO(comp, getCompat(scalaTarget, compat, expected), Left(NoResult(s"Failed for target $scalaTarget")))
  )

  def testCompletionInfo(
    testTargets: List[ScalaTarget] = testTargets,
    dependencies: Set[DependencyForVersion] = Set(),
    code: String = "",
    expected: List[Either[FailureType, String]] = List(),
    compat: Map[String, List[Either[FailureType, String]]] = Map()
  ): IO[List[Unit]] = testTargets.traverse(scalaTarget =>
    val request = createRequest(scalaTarget, dependencies, code)
    val comp = server.complete(request).getOrElse(ScalaCompletionList(Set(), false)).flatMap { cmps =>
      cmps.items
        .map { cmp =>
          val infoRequest = CompletionInfoRequest(request.options, cmp, request.clientUuid)
          server.completionInfo(infoRequest).value
        }
        .toList
        .sequence
    }

    assertIO(comp, getCompat(scalaTarget, compat, expected), Left(NoResult(s"Failed for target $scalaTarget")))
  )

}
