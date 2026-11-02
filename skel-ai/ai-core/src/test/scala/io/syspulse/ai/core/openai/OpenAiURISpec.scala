package io.syspulse.skel.ai.core.openai

import org.scalatest.{Ignore}
import org.scalatest.wordspec.{ AnyWordSpec}
import org.scalatest.matchers.should.{ Matchers}
import org.scalatest.flatspec.AnyFlatSpec

import io.syspulse.skel.util.Util
import scala.util.Success
import io.syspulse.skel.ai.core.OpenAiURI

class OpenAiURISpec extends AnyWordSpec with Matchers {
  
  "OpenAiURI" should {
    
    "parse 'openai://'" in {
      val u = OpenAiURI("openai://")
      u.apiKey should === ("")
      u.model should === (Some("gpt-5.2"))
      u.ops should === (Map())
    }

    "parse 'openai://gpt-5.2'" in {
      val u = OpenAiURI("openai://gpt-5.2")
      u.apiKey should === ("")
      u.model should === (Some("gpt-5.2"))
      u.ops should === (Map())
    }

    "parse 'openai://gpt-5.2?apiKey=xxx'" in {
      val u = OpenAiURI("openai://gpt-5.2?apiKey=xxx")
      u.apiKey should === ("xxx")
      u.model should === (Some("gpt-5.2"))
      u.ops should === (Map("apiKey" -> "xxx"))
    }

    "parse 'openai://API_KEY@gpt-5.2'" in {
      val u = OpenAiURI("openai://API_KEY@gpt-5.2")
      u.apiKey should === ("API_KEY")
      u.model should === (Some("gpt-5.2"))
      u.ops should === (Map())
    }

    "parse 'openai://gpt-5.2?vdb=VDB-1'" in {
      val u = OpenAiURI("openai://gpt-5.2?vdb=VDB-1")
      u.apiKey should === ("")
      u.model should === (Some("gpt-5.2"))
      u.vdb should === (Some("VDB-1"))
    }

    "parse 'openai://gpt-5.2?aid=${AID_1}'" in {
      val u = OpenAiURI("openai://gpt-5.2?aid=${AID_1}")
      u.apiKey should === ("")
      u.model should === (Some("gpt-5.2"))
      u.aid should === (Some(""))
    }
 
  }
}
