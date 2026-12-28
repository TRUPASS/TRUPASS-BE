"""Gemini 호출이 실제 SDK를 거쳐 정한 시간 안에 끊기는지 로컬 서버로 확인한다."""
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import httpx
import pytest
from google import genai

from app.core.cache import TTLCache
from app.core.call_timeout import limit_call
from app.domain.models import TripInput
from app.domain.recommend import RecommendRequest
from app.services.analyzer import GeminiAnalyzer
from app.services.places import GeminiPlaceSelector
from app.services.recommender import GeminiRecommender
from tests.test_recommend import PAYLOAD


@pytest.fixture
def silent_gemini():
    """요청은 받지만 답하지 않는 서버. 받은 X-Server-Timeout을 모아 둔다."""
    released = threading.Event()
    seen: list[str | None] = []

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            seen.append(self.headers.get('X-Server-Timeout'))
            released.wait(10)

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    yield f'http://127.0.0.1:{server.server_port}', seen
    released.set()
    server.shutdown()
    server.server_close()


@pytest.mark.parametrize(('kind', 'call'), [
    (GeminiAnalyzer, lambda target: target.analyze(TripInput(prompt='도쿄'))),
    (GeminiRecommender, lambda target: target.recommend(RecommendRequest.model_validate(PAYLOAD))),
    (GeminiPlaceSelector, lambda target: target._generate('{}')),
])
def test_gemini_call_ends_at_the_given_time(silent_gemini, kind, call):
    url, seen = silent_gemini
    target = kind('fake-key', 'gemini-test', TTLCache(600, 8), timeout=25)
    target._client = genai.Client(api_key='fake-key', http_options={'base_url': url})
    started = time.monotonic()
    with limit_call(0.3), pytest.raises(httpx.TimeoutException):
        call(target)
    assert time.monotonic() - started < 3
    # 서버에는 너무 짧은 값을 보내지 않는다.
    assert seen == ['10']
