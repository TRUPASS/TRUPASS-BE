"""조합 추천 품질 평가. 사용법은 evals/README.md.

    python -m evals.recommend coverage                       # LLM 호출 없음
    python -m evals.recommend run --candidates narrow        # 호출 수만 보여 준다
    python -m evals.recommend run --candidates narrow --yes  # 실제로 부른다(비용 발생)
    python -m evals.recommend compare 이전.json 이후.json      # LLM 호출 없음
"""
import argparse
import hashlib
import json
import time
from collections.abc import Callable
from datetime import datetime
from pathlib import Path
from typing import Any

from app.core.cache import TTLCache
from app.core.config import Settings
from app.services.claude import ClaudeRecommender
from app.services.fallback import FALLBACK_ERRORS
from app.services.recommender import SYSTEM_INSTRUCTION, GeminiRecommender
from google.genai.errors import APIError

from evals.cases import CANDIDATE_SETS, Case, build_request, dataset_digest, load_cases
from evals.scoring import METRICS, reachable, score

RESULTS_DIR = Path(__file__).parent / 'results'
# Gemini가 잠시 못 받는 오류. 추천 품질과 상관없으므로 조금 쉬고 다시 부른다.
RETRY_CODES = {429, 500, 502, 503, 504}
MAX_RETRIES = 3
RETRY_WAIT_SECONDS = 5
Report = dict[str, Any]


def select_cases(only: str | None) -> list[Case]:
    cases = load_cases()
    if not only:
        return cases
    wanted = [name.strip() for name in only.split(',') if name.strip()]
    unknown = set(wanted) - {case['id'] for case in cases}
    if unknown:
        raise SystemExit(f'없는 예시: {", ".join(sorted(unknown))}')
    return [case for case in cases if case['id'] in wanted]


def make_recommender(provider: str, model: str | None, settings: Settings) -> tuple[str, Callable[[], Any]]:
    """모델 하나만 쓴다. 폴백을 쓰면 어떤 모델의 점수인지 알 수 없다."""
    keys = settings.keys_for(provider)
    if not keys:
        raise SystemExit(f'{provider} API 키가 없습니다. 환경 변수를 확인하세요.')
    name = model or settings.models_for(provider)[0]

    def build() -> Any:
        # 반복 호출이 캐시된 답을 다시 받지 않도록 매번 새로 만든다.
        cache, timeout = TTLCache(1, 1), settings.llm_timeout_seconds
        if provider == 'anthropic':
            return ClaudeRecommender(keys[0], name, cache, effort=settings.anthropic_effort, timeout=timeout,
                                     server_fallback=False)
        return GeminiRecommender(keys[0], name, cache, timeout)

    return name, build


def recommend_with_retry(build: Callable[[], Any], request: Any) -> Any:
    for tried in range(MAX_RETRIES + 1):
        try:
            return build().recommend(request)
        except APIError as exc:
            if exc.code not in RETRY_CODES or tried == MAX_RETRIES:
                raise
            time.sleep(RETRY_WAIT_SECONDS * (tried + 1))


def run_cases(cases: list[Case], candidates: str, repeat: int, build: Callable[[], Any],
              delay: float = 0) -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    calls = 0

    def counted() -> Any:
        nonlocal calls
        calls += 1
        return build()

    for case in cases:
        request = build_request(case, candidates)
        for attempt in range(1, repeat + 1):
            if rows and delay:
                time.sleep(delay)
            started, calls = time.monotonic(), 0
            result, error, tokens = None, None, (None, None)
            try:
                result, _, *tokens = recommend_with_retry(counted, request)
            except FALLBACK_ERRORS as exc:
                error = type(exc).__name__
            names = {c.key: c.name for c in request.stays} | {c.key: c.carrier for c in request.flights}
            rows.append({
                'case': case['id'], 'category': case['category'], 'attempt': attempt, 'error': error,
                'calls': calls,
                'seconds': round(time.monotonic() - started, 2), 'tokens': list(tokens),
                'scores': score(case, request, result),
                'summary': result.summary if result else None,
                'options': [{'flight': names[o.flight_key], 'stay': names[o.stay_key], 'title': o.title,
                             'reason': o.reason} for o in result.options] if result else [],
            })
            failed = [name for name, passed in rows[-1]['scores'].items() if passed is False]
            print(f'{case["id"]} #{attempt}: {error or ("실패 " + ", ".join(failed) if failed else "통과")}', flush=True)
    return rows


def rates(rows: list[dict[str, Any]]) -> dict[str, tuple[int, int]]:
    """항목별 (통과, 해당) 수."""
    counts = {}
    for name in METRICS:
        values = [row['scores'][name] for row in rows if row['scores'][name] is not None]
        counts[name] = (sum(values), len(values))
    return counts


def _rate(passed: int, count: int) -> str:
    return f'{passed}/{count} ({passed / count:.0%})' if count else '-'


def print_report(report: Report) -> None:
    print(f'\n{report["provider"]}:{report["model"]} · 후보 {report["candidates"]} · 평가 {len(report["rows"])}번 '
          f'· 실제 LLM 호출 {report["calls"]}번')
    for name, (passed, count) in rates(report['rows']).items():
        print(f'  {METRICS[name]}: {_rate(passed, count)}')


def compare(before: Report, after: Report) -> None:
    if before['dataset'] != after['dataset']:
        raise SystemExit('예시, 후보 데이터, 채점 규칙 중 하나가 달라 비교할 수 없습니다. 같은 조건으로 다시 실행하세요.')
    if {r['case'] for r in before['rows']} != {r['case'] for r in after['rows']}:
        raise SystemExit('실행한 예시가 달라 비교할 수 없습니다.')
    for field, label in (('model', '모델'), ('candidates', '후보'), ('prompt', '프롬프트'), ('repeat', '반복')):
        if before[field] != after[field]:
            print(f'{label}: {before[field]} → {after[field]}')
    old, new = rates(before['rows']), rates(after['rows'])
    for name, label in METRICS.items():
        print(f'  {label}: {_rate(*old[name])} → {_rate(*new[name])}')

    def failures(report: Report) -> set[tuple[str, str]]:
        return {(row['case'], name) for row in report['rows'] for name, ok in row['scores'].items() if ok is False}

    for title, changed in (('나아진 예시', failures(before) - failures(after)),
                           ('나빠진 예시', failures(after) - failures(before))):
        print(f'\n{title}: {len(changed) or "없음"}')
        for case, name in sorted(changed):
            print(f'  {case}: {METRICS[name]}')


def coverage(cases: list[Case]) -> dict[str, list[str]]:
    """바라는 조건을 모두 채우는 조합이 후보에 없는 예시."""
    missing = {}
    for candidates in CANDIDATE_SETS:
        found = {case['id']: reachable(case, build_request(case, candidates)) for case in cases}
        missing[candidates] = [name for name, ok in found.items() if ok is False]
        count = sum(ok is not None for ok in found.values())
        print(f'{candidates}: 조건을 모두 채우는 조합이 있는 예시 {_rate(count - len(missing[candidates]), count)}')
        if missing[candidates]:
            print(f'  없음: {", ".join(missing[candidates])}')
    return missing


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(prog='python -m evals.recommend', description='조합 추천 품질 평가')
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('coverage', help='후보 안에 조건을 채우는 조합이 있는지(LLM 호출 없음)')
    runner = commands.add_parser('run', help='LLM으로 추천을 받아 채점')
    runner.add_argument('--candidates', choices=CANDIDATE_SETS, required=True)
    runner.add_argument('--provider', choices=('gemini', 'anthropic'), default='gemini')
    runner.add_argument('--model', help='비우면 환경 변수의 첫 모델')
    runner.add_argument('--only', help='예시 id를 쉼표로')
    runner.add_argument('--repeat', type=int, default=1, help='예시마다 부르는 횟수')
    runner.add_argument('--delay', type=float, default=0, help='호출 사이에 쉬는 시간(초). 분당 한도가 낮을 때')
    runner.add_argument('--out', type=Path, help='결과 파일. 비우면 evals/results 아래에 만든다')
    runner.add_argument('--yes', action='store_true', help='실제로 LLM을 부른다(비용 발생)')
    comparer = commands.add_parser('compare', help='두 결과 파일 비교(LLM 호출 없음)')
    comparer.add_argument('before', type=Path)
    comparer.add_argument('after', type=Path)
    args = parser.parse_args(argv)

    if args.command == 'coverage':
        coverage(load_cases())
        return
    if args.command == 'compare':
        compare(*(json.loads(path.read_text(encoding='utf-8')) for path in (args.before, args.after)))
        return

    if args.repeat < 1:
        parser.error('--repeat는 1 이상이어야 합니다.')
    if args.delay < 0:
        parser.error('--delay는 0 이상이어야 합니다.')
    cases = select_cases(args.only)
    count = len(cases) * args.repeat
    # 다시 부르는 것은 Gemini 오류뿐이다.
    most = count * (MAX_RETRIES + 1) if args.provider == 'gemini' else count
    print(f'LLM 호출 {count}번 (예시 {len(cases)}개 × {args.repeat}번), 재시도를 포함하면 최대 {most}번')
    if not args.yes:
        print('실제로 부르려면 --yes를 붙이세요. 비용이 듭니다.')
        return
    model, build = make_recommender(args.provider, args.model, Settings())
    rows = run_cases(cases, args.candidates, args.repeat, build, args.delay)
    report = {
        'created_at': datetime.now().astimezone().isoformat(timespec='seconds'), 'provider': args.provider,
        'model': model, 'candidates': args.candidates, 'repeat': args.repeat, 'dataset': dataset_digest(),
        'prompt': hashlib.sha256(SYSTEM_INSTRUCTION.encode()).hexdigest()[:12],
        'calls': sum(row['calls'] for row in rows), 'rows': rows,
    }
    out = args.out or RESULTS_DIR / f'{datetime.now():%Y%m%d-%H%M%S}-{args.candidates}.json'
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print_report(report)
    print(f'결과: {out}')


if __name__ == '__main__':
    main()
