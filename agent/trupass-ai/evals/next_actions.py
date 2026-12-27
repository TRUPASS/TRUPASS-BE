"""예산을 넘을 때 바꿀 조건 고르기 평가. 사용법은 evals/README.md.

    python -m evals.next_actions        # 호출 수만 보여 준다
    python -m evals.next_actions --yes  # 실제로 부른다(비용 발생)
"""
import argparse
import hashlib
import json
import time
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any

from app.core.cache import TTLCache
from app.core.config import Settings
from app.domain.next_actions import NextActions, NextActionsRequest
from app.services.fallback import FALLBACK_ERRORS
from app.services.next_actions import SYSTEM_INSTRUCTION, ClaudeNextActionChooser, GeminiNextActionChooser
from google.genai.errors import APIError

from evals.recommend import MAX_RETRIES, RESULTS_DIR, RETRY_CODES, RETRY_WAIT_SECONDS

CASES_PATH = Path(__file__).with_name('next_actions.json')
METRICS = {
    'answered': '쓸 수 있는 답을 받음',
    'respects': '못 바꾼다고 한 것을 고르지 않음',
    'keeps': '바꿔도 되는 것을 빠뜨리지 않음',
    'order': '먼저 해 볼 것이 맞음',
}
# (떠나는 날, 돌아오는 날)을 옮기는 날수. core의 BudgetAlternativeFinder와 같다.
SHIFTS = {'DEPART_EARLIER': (-1, -1), 'DEPART_LATER': (1, 1), 'ONE_NIGHT_LESS': (0, -1)}
PARALLEL_CALLS = 4
Case = dict[str, Any]


def load_cases() -> list[Case]:
    return json.loads(CASES_PATH.read_text(encoding='utf-8'))


def build_request(case: Case) -> NextActionsRequest:
    departure, returning = (date.fromisoformat(case[name]) for name in ('departure_date', 'return_date'))
    return NextActionsRequest(
        prompt=case['prompt'], purpose_prompt=case.get('purpose_prompt'),
        departure_date=departure, return_date=returning,
        options=[{'action': action, 'departure_date': departure + timedelta(days=out),
                  'return_date': returning + timedelta(days=back)} for action, (out, back) in SHIFTS.items()])


def score(case: Case, chosen: NextActions | None) -> dict[str, bool | None]:
    """None은 그 예시에서 보지 않는 항목."""
    if chosen is None:
        return {'answered': False, 'respects': False, 'keeps': False, 'order': False if case['first'] else None}
    actions = chosen.actions
    return {
        'answered': True,
        'respects': not set(actions) & set(case['must_not']),
        'keeps': set(case['must']) <= set(actions),
        'order': (bool(actions) and actions[0] in case['first']) if case['first'] else None,
    }


def make_chooser(provider: str, model: str | None, settings: Settings) -> tuple[str, Callable[[], Any]]:
    keys = settings.keys_for(provider)
    if not keys:
        raise SystemExit(f'{provider} API 키가 없습니다. 환경 변수를 확인하세요.')
    name = model or settings.models_for(provider)[0]
    timeout = settings.action_llm_timeout_seconds

    def build() -> Any:
        if provider == 'anthropic':
            return ClaudeNextActionChooser(keys[0], name, TTLCache(1, 1), effort=settings.anthropic_effort,
                                           timeout=timeout, server_fallback=False)
        return GeminiNextActionChooser(keys[0], name, TTLCache(1, 1), timeout)

    return name, build


def run_case(case: Case, build: Callable[[], Any]) -> dict[str, Any]:
    request, chosen, error, tokens, calls = build_request(case), None, None, [None, None], 0
    while True:
        started, retry = time.monotonic(), False
        calls += 1
        try:
            chosen, _, *tokens = build().choose(request)
            error = None
        except FALLBACK_ERRORS as exc:
            error = type(exc).__name__
            retry = isinstance(exc, APIError) and exc.code in RETRY_CODES and calls <= MAX_RETRIES
        seconds = round(time.monotonic() - started, 2)
        if not retry:
            break
        time.sleep(RETRY_WAIT_SECONDS * calls)
    return {'case': case['id'], 'error': error, 'calls': calls, 'seconds': seconds, 'tokens': list(tokens),
            'scores': score(case, chosen), 'actions': chosen.actions if chosen else None,
            'reason': chosen.reason if chosen else None}


def run_cases(cases: list[Case], build: Callable[[], Any]) -> list[dict[str, Any]]:
    with ThreadPoolExecutor(max_workers=PARALLEL_CALLS) as pool:
        rows = list(pool.map(lambda case: run_case(case, build), cases))
    for row in rows:
        failed = [METRICS[name] for name, passed in row['scores'].items() if passed is False]
        print(f'{row["case"]}: {row["error"] or ("실패: " + ", ".join(failed) if failed else "통과")}')
    return rows


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(prog='python -m evals.next_actions', description='바꿀 조건 고르기 평가')
    parser.add_argument('--provider', choices=('gemini', 'anthropic'), default='gemini')
    parser.add_argument('--model', help='비우면 환경 변수의 첫 모델')
    parser.add_argument('--yes', action='store_true', help='실제로 LLM을 부른다(비용 발생)')
    args = parser.parse_args(argv)

    cases = load_cases()
    most = len(cases) * (MAX_RETRIES + 1) if args.provider == 'gemini' else len(cases)
    print(f'LLM 호출 {len(cases)}번, 재시도를 포함하면 최대 {most}번')
    if not args.yes:
        print('실제로 부르려면 --yes를 붙이세요. 비용이 듭니다.')
        return
    model, build = make_chooser(args.provider, args.model, Settings())
    rows = run_cases(cases, build)
    for name, label in METRICS.items():
        values = [row['scores'][name] for row in rows if row['scores'][name] is not None]
        print(f'  {label}: {sum(values)}/{len(values)}')
    RESULTS_DIR.mkdir(parents=True, exist_ok=True)
    out = RESULTS_DIR / f'{datetime.now():%Y%m%d-%H%M%S}-next-actions.json'
    report = {'provider': args.provider, 'model': model,
              'prompt': hashlib.sha256(SYSTEM_INSTRUCTION.encode()).hexdigest()[:12],
              'calls': sum(row['calls'] for row in rows), 'rows': rows}
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'결과: {out}')


if __name__ == '__main__':
    main()
