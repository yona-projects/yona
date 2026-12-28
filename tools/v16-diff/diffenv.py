"""비교 도구의 파이썬 스크립트가 함께 쓰는 위치이다. 작업 폴더는 환경 변수 YONA_DIFF_ROOT로 정하고, 주지 않으면 저장소의 상위 폴더이다(`env.sh`와 같다)."""
import os

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
ROOT = os.environ.get("YONA_DIFF_ROOT") or os.path.dirname(REPO)
WORK = os.path.join(ROOT, "yona-diff-work")
OUT = os.path.join(ROOT, "yona-diff-v2")
V16 = os.path.join(ROOT, "yona-v1.16-release", "yona-1.16.0")
