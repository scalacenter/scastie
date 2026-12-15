package org.scastie.client.i18n

import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport

@JSImport("@resources/locales/en.po?raw", JSImport.Default)
@js.native
object EnPo extends js.Any

@JSImport("@resources/locales/ja.po?raw", JSImport.Default)
@js.native
object JaPo extends js.Any

@JSImport("@resources/locales/pt-BR.po?raw", JSImport.Default)
@js.native
object PtBRPo extends js.Any

@JSImport("@resources/locales/es.po?raw", JSImport.Default)
@js.native
object EsPo extends js.Any

@JSImport("@resources/locales/de-DE.po?raw", JSImport.Default)
@js.native
object DeDEPo extends js.Any

object Languages {

  val available: Map[String, String] = Map(
    "en" -> (EnPo.asInstanceOf[String]),
    "ja" -> (JaPo.asInstanceOf[String]),
    "pt-BR" -> (PtBRPo.asInstanceOf[String]),
    "es" -> (EsPo.asInstanceOf[String]),
    "de-DE" -> (DeDEPo.asInstanceOf[String])
  )

}
