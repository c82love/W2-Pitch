#!/bin/bash
# 1.3.4: 사람 인식 모델(Google MediaPipe Pose Landmarker, Apache 2.0)을 빌드할 때 받아 앱 안에 넣어요.
# 저장소에는 올리지 않아요(.gitignore *.task). 못 받으면 앱은 예전 엔진(ML Kit)으로 돌아가요.
set -u
mkdir -p app/assets
B=https://storage.googleapis.com/mediapipe-models/pose_landmarker
for m in full lite; do
  f=app/assets/pose_landmarker_$m.task
  if curl -fsSL --retry 3 -o "$f" "$B/pose_landmarker_$m/float16/latest/pose_landmarker_$m.task" && [ "$(stat -c %s "$f")" -gt 1000000 ]; then
    echo "사람 인식 모델 $m: 넣었어요 ($(stat -c %s "$f") bytes)"
  else
    rm -f "$f"
    echo "사람 인식 모델 $m: 받지 못함 - 앱은 예전 엔진으로 돌아가요"
  fi
done
exit 0
