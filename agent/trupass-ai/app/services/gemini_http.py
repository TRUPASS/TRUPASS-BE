import math

# 짧은 X-Server-Timeout은 Gemini 서버가 거절할 수 있어 이보다 작은 값은 보내지 않는다(정확한 최솟값은 확인하지 못했다).
MIN_SERVER_TIMEOUT_SECONDS = 10


def http_options(timeout: float):
    """호출 한 번의 제한 시간. SDK는 이 값을 넣지 않으면 응답을 끝없이 기다린다.

    SDK가 timeout 값을 그대로 X-Server-Timeout으로 보내므로, 짧은 시간에는 여유 있는 값을 직접 넣는다.
    우리 쪽에서 기다리는 시간은 그대로 timeout이다.
    """
    from google.genai import types

    server_timeout = max(MIN_SERVER_TIMEOUT_SECONDS, math.ceil(timeout))
    return types.HttpOptions(timeout=max(1, int(timeout * 1000)),
                             headers={'X-Server-Timeout': str(server_timeout)})
