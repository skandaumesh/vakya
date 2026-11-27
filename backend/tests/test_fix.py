"""The Vakya keyboard's grammar check: /fix."""

import pytest
from fastapi.testclient import TestClient

from app import config, llm, main, usage
from app.prompts import render_fix_input
from app.schemas import FixOutput

client = TestClient(main.app)


@pytest.fixture
def fake(monkeypatch):
    seen = {}

    async def _parse(system, user_content, output_format, max_tokens, **kw):
        seen["system"], seen["input"], seen["format"] = system, user_content, output_format
        return FixOutput(fixed=seen["fixed"]), 5

    monkeypatch.setattr(llm, "_parse", _parse)
    return seen


def test_mistakes_are_fixed(fake):
    fake["fixed"] = "I'll be there in ten minutes, the traffic is bad."
    r = client.post("/fix", json={"text": "ill be their in ten minutes traffic is bad"})
    assert r.status_code == 200, r.text
    assert r.json()["fixed"] == "I'll be there in ten minutes, the traffic is bad." and r.json()["changed"] is True
    assert fake["format"] is FixOutput
    assert '"ill be their in ten minutes traffic is bad"' in fake["input"]


def test_a_fine_message_comes_back_as_it_was(fake):
    fake["fixed"] = "see you at 6 da"
    r = client.post("/fix", json={"text": "see you at 6 da "})
    assert r.json() == {"fixed": "see you at 6 da ", "changed": False, "latency_ms": r.json()["latency_ms"]}


def test_kanglish_is_kept_by_the_instructions():
    from app.prompts import FIX_SYSTEM
    assert "Kanglish" in FIX_SYSTEM and "never make it formal" in FIX_SYSTEM.lower()
    assert render_fix_input('say "hi"') == '<message>"say \\"hi\\""</message>'


def test_grammar_checks_have_their_own_daily_allowance(fake, monkeypatch):
    fake["fixed"] = "Hi."
    monkeypatch.setattr(config, "FIX_DAILY_LIMIT", 2)
    monkeypatch.setattr(config, "DAILY_LIMIT", 1)
    usage._counts.clear()
    headers = {"X-Vakya-Device": "phone-fix-test"}
    assert [client.post("/fix", json={"text": "hi"}, headers=headers).status_code for _ in range(3)] == [200, 200, 429]
    # AI replies are counted apart.
    assert usage.used_today("phone-fix-test") == 0
