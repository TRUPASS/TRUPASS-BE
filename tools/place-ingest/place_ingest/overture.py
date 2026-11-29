"""Overture Maps 공개 S3(익명)에서 장소를 범위로 읽는다.

파일이 공간 순서로 정렬돼 있어 bbox 필터만 걸면 필요한 행 그룹만 읽는다(후쿠오카 시내 약 5만 곳, 수 초).
HTTPS 프록시 환경 변수(HTTPS_PROXY)가 있으면 그 프록시를 거친다. AWS C++ SDK는 이 변수를 스스로 읽지 않는다.
"""

import os
from collections.abc import Iterator
from typing import Any
from urllib.parse import urlparse

import pyarrow.compute as pc
import pyarrow.dataset as ds
import pyarrow.fs as pafs

from .cities import City

BUCKET = "overturemaps-us-west-2"
REGION = "us-west-2"
_COLUMNS = [
    "id",
    "names",
    "taxonomy",
    "confidence",
    "websites",
    "addresses",
    "sources",
    "operating_status",
    "bbox",
]


def _filesystem() -> pafs.S3FileSystem:
    proxy = os.environ.get("HTTPS_PROXY") or os.environ.get("https_proxy")
    if not proxy:
        return pafs.S3FileSystem(anonymous=True, region=REGION)
    parsed = urlparse(proxy)
    options = {"scheme": parsed.scheme or "http", "host": parsed.hostname, "port": parsed.port or 80}
    return pafs.S3FileSystem(anonymous=True, region=REGION, proxy_options=options)


def latest_release() -> str:
    """가장 최근 릴리스 이름(예: 2026-11-18.0)."""
    infos = _filesystem().get_file_info(pafs.FileSelector(f"{BUCKET}/release/"))
    releases = sorted(info.base_name for info in infos if info.type == pafs.FileType.Directory)
    if not releases:
        raise RuntimeError("Overture 릴리스를 찾지 못했습니다")
    return releases[-1]


def read_places(city: City, release: str, batch_size: int = 20_000) -> Iterator[dict[str, Any]]:
    """도시 범위 안의 장소를 한 행씩(dict) 돌려준다."""
    dataset = ds.dataset(
        f"{BUCKET}/release/{release}/theme=places/type=place/",
        filesystem=_filesystem(),
        format="parquet",
    )
    in_city = (
        (pc.field("bbox", "xmin") >= city.xmin)
        & (pc.field("bbox", "xmax") <= city.xmax)
        & (pc.field("bbox", "ymin") >= city.ymin)
        & (pc.field("bbox", "ymax") <= city.ymax)
    )
    columns = [c for c in _COLUMNS if c in dataset.schema.names]
    for batch in dataset.to_batches(filter=in_city, columns=columns, batch_size=batch_size):
        yield from batch.to_pylist()
