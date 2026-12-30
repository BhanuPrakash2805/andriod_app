package com.aura.ai

import com.aura.ai.agent.AgentStatus
import com.aura.ai.agent.Phase
import com.aura.ai.service.IslandMode
import com.aura.ai.service.IslandVisual
import org.junit.Assert.assertEquals
import org.junit.Test

class IslandVisualTest {

    @Test fun listeningShowsHeardText() {
        val v = IslandVisual.of(AgentStatus(Phase.LISTENING, "Listening"), null, "open YouTube", "Listening.")
        assertEquals(IslandMode.LISTENING, v.mode)
        assertEquals("Listening", v.title)
        assertEquals("\u201Copen YouTube\u201D", v.text)
    }

    @Test fun listeningWithoutHeardUsesFallback() {
        val v = IslandVisual.of(AgentStatus.listening, null, "", "Say what to do.")
        assertEquals("Say what to do.", v.text)
    }

    @Test fun thinkingAndActingShowProcessing() {
        val thinking = IslandVisual.of(AgentStatus(Phase.THINKING, "Thinking", "open YouTube"), null, "", "Listening.")
        assertEquals(IslandMode.PROCESSING, thinking.mode)
        assertEquals("Thinking", thinking.title)
        assertEquals("open YouTube", thinking.text)

        val acting = IslandVisual.of(AgentStatus(Phase.ACTING, "Opening YouTube"), null, "", "Listening.")
        assertEquals(IslandMode.PROCESSING, acting.mode)
        assertEquals("Opening YouTube", acting.title)
    }

    @Test fun speakingOverridesCurrentStatus() {
        val v = IslandVisual.of(AgentStatus(Phase.ACTING, "Opening YouTube"), "Here is what I found.\nSecond line", "", "Listening.")
        assertEquals(IslandMode.SPEAKING, v.mode)
        assertEquals("Speaking", v.title)
        assertEquals("Here is what I found.", v.text)
    }

    @Test fun doneShowsAnswerAndErrorShowsError() {
        val done = IslandVisual.of(AgentStatus(Phase.DONE, "Answer", "It is 10:22."), null, "", "Listening.")
        assertEquals(IslandMode.ANSWER, done.mode)
        assertEquals("It is 10:22.", done.text)

        val error = IslandVisual.of(AgentStatus(Phase.ERROR, "Speech problem", "No microphone"), null, "", "Listening.")
        assertEquals(IslandMode.ERROR, error.mode)
        assertEquals("Speech problem", error.title)
    }
}
