package org.scastie.client.components

import org.scastie.api._
import org.scastie.buildinfo.BuildInfo
import japgolly.scalajs.react._
import japgolly.scalajs.react.component.builder.Lifecycle.RenderScope
import org.scalajs.dom
import typings.fuseJs.mod.{default => Fuse, IFuseOptions, FuseOptionKeyObject}

import scala.concurrent.Future
import scala.util.Success

import vdom.all._
import dom.ext.KeyCode
import dom.{HTMLInputElement, HTMLElement}
import scalajs.js.Thenable.Implicits._
import scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js
import scala.scalajs.js.timers._
import scala.concurrent.duration.DurationInt

import io.circe._
import io.circe.syntax._
import io.circe.parser._
import org.scastie.client.i18n.I18n

final case class ScaladexSearch(
    removeScalaDependency: ScalaDependency ~=> Callback,
    updateDependencyVersion: (ScalaDependency, String) ~=> Callback,
    addScalaDependency: (ScalaDependency, Project) ~=> Callback,
    libraries: Set[ScalaDependency],
    scalaTarget: SbtScalaTarget,
    isDarkTheme: Boolean,
    language: String
) {
  @inline def render: VdomElement = ScaladexSearch.component(this)
}

object ScaladexSearch {

  implicit val propsReusability: Reusability[ScaladexSearch] =
    Reusability.derive[ScaladexSearch]

  implicit val selectedReusability: Reusability[Selected] =
    Reusability.derive[Selected]

  implicit val resultsReusability: Reusability[SearchResults] =
    Reusability.derive[SearchResults]

  implicit val stateReusability: Reusability[SearchState] =
    Reusability.derive[SearchState]

  private def toQuery(in: Map[String, String]): String =
    in.map { case (k, v) => s"$k=$v" }.mkString("?", "&", "")

  private final case class ScaladexNotFound(url: String) extends Exception(s"Scaladex responded with 404 for $url")

  private def fetchText(url: String): Future[String] =
    dom.fetch(url).toFuture.flatMap { response =>
      if (response.ok) response.text().toFuture
      else if (response.status == 404) Future.failed(ScaladexNotFound(url))
      else Future.failed(new Exception(s"Scaladex responded with ${response.status} for $url"))
    }

  def queryAndParse(t: SbtScalaTarget, query: String): Future[List[(Project, ScalaTarget)]] = {
    val q = toQuery(t.scaladexRequest + ("q" -> query))
    fetchText(scaladexApiUrl + "/search" + q).map { text =>
      decode[List[Project]](text).getOrElse(Nil).map(_ -> t)
    }
  }

  private def fetchSelected(project: Project, artifact: String, target: SbtScalaTarget, version: Option[String]) = {
      val query = toQuery(
        Map(
          "organization" -> project.organization,
          "repository" -> project.repository
        ) ++ target.scaladexRequest
      )

      for {
        text <- fetchText(scaladexApiUrl + "/project" + query)

        artifactText <- fetchText(scaladexApiUrl + s"/v1/projects/${project.organization}/${project.repository}/versions/latest")
          .recover { case _: ScaladexNotFound => "[]" }
        artifactJson = parse(artifactText).getOrElse(Json.Null)

        matchingArtifact: Option[Json] = artifactJson.asArray.getOrElse(Vector.empty).find { artifactObj =>
          val artifactId = artifactObj.hcursor.get[String]("artifactId").getOrElse("")
          val targetSuffix = target.targetType match {
            case ScalaTargetType.Scala3 => "_3"
            case ScalaTargetType.Scala2 => s"_${target.binaryScalaVersion}"
            case ScalaTargetType.JS => s"_sjs1_${target.binaryScalaVersion}"
          }
          artifactId == artifact || artifactId == s"${artifact}${targetSuffix}"
        }
        matchingGroupId = matchingArtifact.flatMap(obj => obj.hcursor.get[String]("groupId").toOption)
        matchingVersion = version.orElse(matchingArtifact.flatMap(obj => obj.hcursor.get[String]("version").toOption))
      } yield {
        decode[ReleaseOptions](text).toOption.map{ options =>
          {
            Selected(
              project = project,
              release = ScalaDependency(
                groupId = matchingGroupId.getOrElse(options.groupId),
                artifact = artifact,
                target = target,
                version = matchingVersion.getOrElse(options.version),
              ),
              options = options,
            )
          }
        }
      }
    }

  def addArtifact(projectAndArtifact: (Project, String, Option[String]), target: ScalaTarget, state: hooks.Hooks.UseStateF[CallbackTo, SearchState], props: ScaladexSearch): Callback = {
    val (project, artifact, version) = projectAndArtifact
    if (state.value.selecteds.exists(_.matches(project, artifact))) Callback(())
    else
      Callback.future {
        target match {
          case sbtScalaTarget: SbtScalaTarget =>
            fetchSelected(project, artifact, sbtScalaTarget, version).map {
              case Some(selected) if !state.value.selecteds.exists(_.release.matches(selected.release)) =>
                state.modState(_.addSelected(selected)) >> props.addScalaDependency(selected.release -> selected.project)
              case _ => Callback(())
            }.recover { case error =>
              Callback(dom.console.warn(s"Could not add $artifact: ${error.getMessage}"))
            }
          case _ => Future.successful(Callback(()))
        }
      }
  }

  private[ScaladexSearch] object SearchState {
    def default: SearchState = {
      SearchState(
        results = SearchResults(
          query = "",
          projects = List.empty,
          selecteds = List.empty,
        ),
        selectedIndex = 0,
      )
    }
  }

  private[ScaladexSearch] case class Selected(
      project: Project,
      release: ScalaDependency,
      options: ReleaseOptions
  ) {
    def matches(p: Project, artifact: String) = p == project && release.artifact == artifact
  }

  /** Every copy searches again, so `selectedIndex` stays outside: moving the selection reuses the finished list. */
  private[ScaladexSearch] case class SearchResults(
      query: String,
      projects: List[(Project, ScalaTarget)],
      selecteds: List[Selected],
  ) {

    private val selectedProjectsArtifacts = selecteds
      .map(selected => (selected.project, selected.release.artifact, None, selected.release.target))
      .toSet

    val search: List[(Project, String, Option[String], ScalaTarget)] = {
      val results = projects
        .flatMap {
          case (project, target) => project.artifacts.map(artifact => (project, artifact, None, target))
        }
        .filter { projectAndArtifact =>
          !selectedProjectsArtifacts.contains(projectAndArtifact)
        }

      if (query.nonEmpty) {
        val jsItems: js.Array[js.Dynamic] = js.Array(results.map { case (project, artifact, _, _) =>
          js.Dynamic.literal(
            artifact = artifact,
            repository = project.repository,
            organization = project.organization
          ): js.Dynamic
        }: _*)

        val options = IFuseOptions[js.Dynamic]()
          .setKeysVarargs(
            FuseOptionKeyObject[js.Dynamic]("artifact").setWeight(2.0),
            FuseOptionKeyObject[js.Dynamic]("repository").setWeight(1.0),
            FuseOptionKeyObject[js.Dynamic]("organization").setWeight(0.5)
          )
          .setThreshold(0.4)

        val fuse = new Fuse(jsItems, options)
        val fuseResults = fuse.search(query)
        val found: List[Int] = fuseResults.toList.map(result => result.refIndex.toInt)
        val isFound = found.toSet

        // Scaladex also matches descriptions, topics and readmes, so the rows that Fuse skips follow at the end.
        found.map(results) ++ results.zipWithIndex.collect { case (result, index) if !isFound(index) => result }
      } else {
        results.sortBy { case (project, artifact, _, _) =>
          (project.organization, project.repository, artifact)
        }
      }
    }
  }

  private[ScaladexSearch] case class SearchState(results: SearchResults, selectedIndex: Int) {
    def query: String = results.query
    def selecteds: List[Selected] = results.selecteds
    def search: List[(Project, String, Option[String], ScalaTarget)] = results.search

    def setQuery(query: String): SearchState = {
      copy(results = results.copy(query = query))
    }

    def setSelecteds(selecteds: List[Selected]): SearchState = {
      copy(results = results.copy(selecteds = selecteds))
    }

    def removeSelected(selected: Selected): SearchState = {
      setSelecteds(selecteds.filterNot(_.release.matches(selected.release)))
    }

    def retainSelecteds(libraries: Set[ScalaDependency]): SearchState = {
      setSelecteds(selecteds.filter(selected => libraries.exists(_.matches(selected.release))))
    }

    def addSelected(selected: Selected): SearchState = {
      setSelecteds(
        selected :: selecteds.filterNot(_.release.matches(selected.release))
      )
    }

    def updateVersion(selected: Selected, version: String): SearchState = {
      val updated = selected.copy(release = selected.release.copy(version = version), options = selected.options.copy(version = version))
      setSelecteds(
        selecteds.filterNot(_.release.matches(updated.release)) :+ updated
      )
    }

    def setProjects(projects: List[(Project, ScalaTarget)]): SearchState = {
      copy(results = results.copy(projects = projects), selectedIndex = 0)
    }

    def clearProjects: SearchState = {
      setProjects(List())
    }
  }

  // private val scaladexBaseUrl = "http://localhost:8080"
  private val scaladexBaseUrl = "https://index.scala-lang.org"
  private val scaladexApiUrl = scaladexBaseUrl + "/api"

  private implicit val projectOrdering: Ordering[Project] =
    Ordering.by { project: Project =>
      (project.organization, project.repository)
    }

  private implicit val scalaDependenciesOrdering: Ordering[ScalaDependency] =
    Ordering.by { scalaDependency: ScalaDependency =>
      scalaDependency.artifact
    }

  private implicit val selectedOrdering: Ordering[Selected] =
    Ordering.by { selected: Selected =>
      (selected.project, selected.release)
    }

  private val projectListRef = Ref[HTMLElement]
  private val searchInputRef = Ref[HTMLInputElement]

  private val searchDebounce = 300.millis

  private def render(
      props: ScaladexSearch,
      state: hooks.Hooks.UseStateF[CallbackTo, SearchState],
      pendingSearch: hooks.Hooks.UseRef[Option[SetTimeoutHandle]]
  ): VdomElement = {
    def keyDown(e: ReactKeyboardEventFromInput): Callback = {

      if (e.keyCode == KeyCode.Down || e.keyCode == KeyCode.Up) {
        val diff =
          if (e.keyCode == KeyCode.Down) +1
          else -1

        def clamp(max: Int, v: Int) =
          if (v >= max) max - 1
          else if (v < 0) 0
          else v

        def interpolate(b: Int, d: Int, x: Int): Double = {
          b.toDouble / d.toDouble * x.toDouble
        }

        def scrollToSelected(selected: Int, total: Int) = {
          projectListRef.unsafeGet().scrollTop = Math.abs(
            interpolate(projectListRef.unsafeGet().scrollHeight, total, selected + diff)
          )
        }

        def selectProject =
          state.modState(
            s =>
              s.copy(
                selectedIndex = clamp(s.search.size, s.selectedIndex + diff)
            )
          )

        def scrollToSelectedProject = Callback {
          scrollToSelected(state.value.selectedIndex, state.value.search.size)
        }

        selectProject >>
          e.preventDefaultCB >>
          scrollToSelectedProject

      } else if (e.keyCode == KeyCode.Enter) {

        def addArtifactIfInRange =
          for {
            _ <- if (0 <= state.value.selectedIndex && state.value.selectedIndex < state.value.search.size) {
              val (p, a, v, t) = state.value.search(state.value.selectedIndex)
              addArtifact((p, a, v), t, state, props)
            } else Callback.empty
          } yield ()

        addArtifactIfInRange >> Callback(searchInputRef.unsafeGet().focus())
      } else {
        Callback.empty
      }
    }

    def removeSelected(selected: Selected): Callback = {

      def removeDependencyLocal = state.modState(_.removeSelected(selected))
      def removeDependecyBackend = props.removeScalaDependency(selected.release)

      removeDependecyBackend >> removeDependencyLocal
    }

    def updateVersion(selected: Selected)(e: ReactEventFromInput): Callback = {
      val version = e.target.value
      def updateDependencyVersionLocal = state.modState(_.updateVersion(selected, version))
      def updateDependencyVersionBackend = props.updateDependencyVersion(selected.release, version)
      updateDependencyVersionBackend >> updateDependencyVersionLocal
    }

    def selectIndex(index: Int): Callback =
      state.modState(s => s.copy(selectedIndex = index))

    def resetQuery: Callback =
      state.modState(_.setQuery("")) >> scheduleFetch("")

    def setQuery(e: ReactEventFromInput): Callback = {
      val query = e.target.value
      state.modState(_.setQuery(query)) >> scheduleFetch(query)
    }

    def scheduleFetch(query: String): Callback = Callback {
      pendingSearch.value.foreach(clearTimeout)
      pendingSearch.value =
        if (query.isEmpty) None
        else Some(setTimeout(searchDebounce)(fetchProjects(query).runNow()))
    } >> state.modState(_.clearProjects).when_(query.isEmpty)

    def fetchProjects(query: String): Callback = {
      val target = props.scalaTarget
      def search(target: SbtScalaTarget): Future[List[(Project, ScalaTarget)]] =
        queryAndParse(target, query).recover { case error =>
          dom.console.warn(s"Scaladex search failed: ${error.getMessage}")
          Nil
        }

      Callback.future {
        val projsForThisTarget = search(target)
        val projects: Future[List[(Project, ScalaTarget)]] = target match {
          // Scala 3 also offers 2.13 artifacts
          case Scala3(_) =>
            projsForThisTarget.zipWith(search(Scala2(BuildInfo.latest213)))(_ ::: _)
          case _ => projsForThisTarget
        }

        projects.map(projects => state.modState(s => if (s.query == query) s.setProjects(projects) else s))
      }
    }

    def selectedIndex(index: Int, selected: Int) =
      (cls := "selected").when(index == selected)

    def renderProject(project: Project,
                      artifact: String,
                      scalaTarget: ScalaTarget,
                      selected: TagMod,
                      handlers: TagMod = EmptyVdom,
                      remove: TagMod = EmptyVdom,
                      options: TagMod = EmptyVdom) = {
      import project._

      val common = TagMod(title := organization, cls := "logo")
      val artifact2 =
        artifact
          .replace(project.repository + "-", "")
          .replace(project.repository, "")

      val label =
        if (project.repository != artifact)
          s"${project.repository} / $artifact2"
        else artifact

      val scaladexLink =
        s"https://scaladex.scala-lang.org/$organization/$repository/$artifact"

      div(cls := "result", selected, handlers)(
        a(cls := "scaladexresult", href := scaladexLink, target := "_blank")(
          i(cls := "fa fa-external-link")
        ),
        remove,
        span(
          logo
            .map(url => img(src := (url + "&s=40"), common, alt := s"$organization logo or avatar"))
            .getOrElse(
              img(src := Assets.placeholder, common, alt := s"placeholder logo for $organization")
            ),
          span(cls := "artifact")(label),
          options,
          if (scalaTarget.binaryScalaVersion != props.scalaTarget.binaryScalaVersion)
            span(cls := "artifact")(s"(Scala ${scalaTarget.binaryScalaVersion} artifacts)")
          else ""
        ),
      )
    }

    def renderOptions(selected: Selected) = {
      div(cls := "select-wrapper")(
        select(
          selected.options.versions.reverse.map(v => option(value := v)(v)).toTagMod,
          value := selected.release.version,
          onChange ==> updateVersion(selected),
        )
      )
    }

    val added = {
      val hideAdded =
        if (state.value.selecteds.isEmpty) display.none
        else EmptyVdom

      div(cls := "added", hideAdded)(
        state.value.selecteds.sorted.map { selected =>
          renderProject(
            selected.project,
            selected.release.artifact,
            selected.release.target,
            i(cls := "fa fa-close")(
              onClick --> removeSelected(selected),
              cls := "remove"
            ),
            options = renderOptions(selected)
          )
        }.toTagMod
      )
    }

    val displayResults =
      if (state.value.search.isEmpty) display.none
      else display.block

    val displayClose =
      if (state.value.search.isEmpty) display.none
      else display.inlineBlock

    def isToolkit(dep: ScalaDependency): Boolean =
      dep.groupId == "org.scala-lang" && dep.artifact == "toolkit"

    val toolkitEnabled = props.libraries.exists(isToolkit)

    def handleToolkitToggle(enabled: Boolean): Callback = {
      val toolkitProject = Project(
        organization = "scala",
        repository = "toolkit",
        logo = Some("https://avatars.githubusercontent.com/u/57059?v=4"),
        artifacts = List("toolkit", "toolkit-test")
      )
      val artifact = "toolkit"
      val versionOpt: Option[String] = None

      if (enabled)
        addArtifact((toolkitProject, artifact, versionOpt), props.scalaTarget, state, props)
      else
        Callback.traverse(props.libraries.filter(isToolkit).toList)(props.removeScalaDependency(_)) >>
          state.modState(s => s.setSelecteds(s.selecteds.filterNot(selected => isToolkit(selected.release))))
    }

    val toolkitSwitchElem = toolkitSwitch(
      isEnabled = toolkitEnabled,
      onToggle = handleToolkitToggle,
      isDarkTheme = props.isDarkTheme
    )

    div(cls := "search", cls := "library")(
      toolkitSwitchElem,
      added,
      div(cls := "search-input")(
        input.search.withRef(searchInputRef)(
          cls := "search-query",
          placeholder := I18n.t("build.search_placeholder"),
          value := state.value.query,
          onChange ==> setQuery,
          onKeyDown ==> keyDown
        ),
        div(cls := "close", displayClose)(
          i(cls := "fa fa-close")(
            onClick --> resetQuery
          )
        )
      ),
      div.withRef(projectListRef)(cls := "results", displayResults)(
        state.value.search.zipWithIndex.map {
          case ((project, artifact, version, target), index) =>
            renderProject(
              project,
              artifact,
              target,
              selected = selectedIndex(index, state.value.selectedIndex),
              handlers = TagMod(
                onClick --> addArtifact((project, artifact, version), target, state, props),
                onMouseOver --> selectIndex(index)
              )
            )
        }.toTagMod
      ),
    )
  }

  private def toolkitSwitch(
    isEnabled: Boolean,
    onToggle: Boolean => Callback,
    isDarkTheme: Boolean
  ): VdomElement = {
    val switchId = s"switch-$label".replace(" ", "-")
    val sliderClass =
    if (isDarkTheme) "switch-slider dark" else "switch-slider"
    div(
      cls := "toolkit-switch",
    )(
      div(cls := "switch")(
        input(
          `type` := "checkbox",
          cls := "switch-input",
          id := switchId,
          checked := isEnabled,
          onChange ==> { (e: ReactEventFromInput) =>
            onToggle(e.target.checked)
          }
        ),
        label(
          cls := sliderClass,
          htmlFor := switchId
        )
      ),
      span(
        cls := "switch-description",
      )(I18n.t("build.enable_toolkit"))
    )
  }

  def updateState(props: ScaladexSearch, state: hooks.Hooks.UseStateF[CallbackTo, SearchState]): Callback = {
    val target = props.scalaTarget
    val getProject: ScalaDependency => Future[Option[Selected]] = dependency => {
      ScaladexSearch.queryAndParse(target, dependency.artifact).flatMap { results =>
        val possibleMatches = results.filter {
          case (project, scalaTarget) => project.artifacts.contains(dependency.artifact)
        }

        val possibleProjects = Future.sequence {
          possibleMatches.map { case (project, scalaTarget) =>
            ScaladexSearch.fetchSelected(
              project,
              dependency.artifact,
              target,
              Some(dependency.version)
            ).map(_.toList)
              .recover { case _: ScaladexNotFound => Nil }
          }
        }

        possibleProjects.map(_.flatten.find(_.release.groupId == dependency.groupId))
      }
    }

    val (scastieRuntime, rest) = props.libraries.partition(_.groupId == "org.scastie")
    val unresolved = rest.toList.filterNot { dependency =>
      state.value.selecteds.exists(selected => selected.release.matches(dependency) && selected.release.version == dependency.version)
    }

    def resolveUnresolved = Callback.future {
      Future.sequence(unresolved.map(dependency => getProject(dependency).transform(Success(_)))).map { outcomes =>
        val resolved = unresolved.zip(outcomes)
        val found = resolved.collect { case (_, Success(Some(selected))) => selected }
        val notFound = resolved.collect { case (dependency, Success(None)) => dependency }
        state.modState(s => found.foldLeft(s)(_.addSelected(_))) >>
          Callback.traverse(notFound)(props.removeScalaDependency(_)) // + display some kind of popup
      }
    }

    state.modState(_.retainSelecteds(rest)) >> resolveUnresolved
  }

  private val component =
    ScalaFnComponent
      .withHooks[ScaladexSearch]
      .useState(SearchState.default)
      .useEffectWithDepsBy((props, _) => props.libraries)((props, state) => _ => updateState(props, state))
      .useRef(Option.empty[SetTimeoutHandle])
      .useEffectOnMountBy((_, _, pendingSearch) => CallbackTo(Callback(pendingSearch.value.foreach(clearTimeout))))
      .renderWithReuse((props, state, pendingSearch) => render(props, state, pendingSearch))

      // .useLayoutEffectOnMountBy((props, ref, prevProps, editorView) => init(props, ref.value, editorView))
      // .useEffectBy(
      //   (props, ref, prevProps, editorView) => updateComponent(props, ref.value, prevProps.value, editorView) >> prevProps.set(Some(props))
      // )useEffectBy
      // .render((_, ref, _, _) => Editor.render(ref.value))(())
      // .
      // .backend(new ScaladexSearchBackend(_))
      // .renderPS(render)
      // .componentDidMount(
      //     props.librariesFrom.toList.sortBy(_._1.artifact).map { lib =>
      //       scope.backend.addArtifact((lib._2, lib._1.artifact, Some(lib._1.version)), lib._1.target, scope.state, localOnly = true)
      //     }
      //   )
      // .componentWillReceiveProps { x =>
      //   println("THIS IS SUPER IMPORTANTES")
      //   println(x)
      //   Callback.traverse(x.nextProps.librariesFrom.toList.sortBy(_._1.artifact)) { lib =>
      //     x.backend.addArtifact((lib._2, lib._1.artifact, Some(lib._1.version)), lib._1.target, x.state, localOnly = true)
      //   }
      // }
      // // .configure(Reusability.shouldComponentUpdate)
      // .build
}
