#!/usr/bin/env python3
"""試験の集計: 常時稼働機の sent.csv と、13T の試験用アプリが書き出した probe.csv を突き合わせる。

  python analyze_probe.py sent.csv probe.csv

出すもの（docs/requirements.md 6.5 の判定に使う）:
  FCM: 送れた数・届いた数・取りこぼし（連番）・遅れの分布・1分以内の割合・Doze 中と画面オフの内訳
  位置: 生きているかの記録（heartbeat）の2時間以上の途切れ、とどまった場所の一覧、行動の変化の数
"""
import csv
import datetime as dt
import statistics
import sys
from collections import Counter


def read(path):
    with open(path, encoding="utf-8") as f:
        return list(csv.DictReader(f))


def t(s):
    return dt.datetime.fromisoformat(s)


def fcm(sent, probe):
    ok = {int(r["seq"]): r for r in sent if r["status"] == "200"}
    failed = [r for r in sent if r["status"] != "200"]
    got = {}
    for r in probe:
        if r["kind"] == "fcm" and r["seq"].isdigit():
            got.setdefault(int(r["seq"]), r)   # 重複して届いたら最初の1つ
    print("## FCM")
    print(f"- 送信の成功 {len(ok)} 通・失敗 {len(failed)} 通")
    if not ok:
        return
    missing = sorted(set(ok) - set(got))
    print(f"- 届いた {len(set(ok) & set(got))} 通・届いていない {len(missing)} 通"
          + (f"（{', '.join(map(str, missing[:30]))}{' …' if len(missing) > 30 else ''}）" if missing else ""))
    delays = [int(got[s]["delay_ms"]) / 1000 for s in sorted(set(ok) & set(got)) if got[s]["delay_ms"]]
    if not delays:
        return
    within = sum(1 for d in delays if d <= 60)
    q = statistics.quantiles(delays, n=20) if len(delays) >= 20 else None
    print(f"- 遅れ: 中央値 {statistics.median(delays):.1f} 秒・最大 {max(delays):.1f} 秒"
          + (f"・95% 点 {q[18]:.1f} 秒" if q else ""))
    print(f"- 1分以内: {within}/{len(delays)}（{within / len(delays):.1%}）。判定の案は 95% 以上かつ取りこぼし 0")
    print("- 1分を超えたもの（受けた時の状態）:")
    for s in sorted(set(ok) & set(got)):
        r = got[s]
        if r["delay_ms"] and int(r["delay_ms"]) > 60_000:
            print(f"  - #{s} {int(r['delay_ms']) / 1000:.0f} 秒 受信 {r['device_time']} "
                  f"画面={r['interactive']} Doze={r['idle']} 段={r['bucket']} 通信={r['network']} {r['detail']}")
    by = Counter((r["interactive"], r["idle"]) for s, r in got.items() if s in ok)
    print("- 受けた時の状態（画面, Doze）: " + "、".join(f"{k}: {v}" for k, v in sorted(by.items())))


def location(probe):
    print("## 位置と生きているか")
    beats = [t(r["device_time"]) for r in probe if r["kind"] == "heartbeat"]
    print(f"- heartbeat {len(beats)} 回")
    gaps = [(a, b) for a, b in zip(beats, beats[1:]) if b - a >= dt.timedelta(hours=2)]
    print(f"- 2時間以上の途切れ: {len(gaps)} 回")
    for a, b in gaps:
        print(f"  - {a:%m-%d %H:%M} 〜 {b:%m-%d %H:%M}（{(b - a).total_seconds() / 3600:.1f} 時間）")
    acts = Counter(r["detail"].split(" event_at")[0] for r in probe if r["kind"] == "activity")
    print("- 行動の変化: " + ("、".join(f"{k} {v}" for k, v in sorted(acts.items())) or "なし"))
    print("- とどまった場所:")
    for r in probe:
        if r["kind"] in ("stay", "stay-failed"):
            print(f"  - {r['device_time'][5:16]} {r['kind']} {r['detail']}")
    others = Counter(r["kind"] for r in probe if r["kind"] not in ("fcm", "heartbeat", "activity", "stay"))
    print("- そのほかの記録: " + "、".join(f"{k} {v}" for k, v in sorted(others.items())))


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    sent, probe = read(sys.argv[1]), read(sys.argv[2])
    fcm(sent, probe)
    print()
    location(probe)


if __name__ == "__main__":
    main()
