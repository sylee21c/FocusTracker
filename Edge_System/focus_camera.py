from pathlib import Path

import cv2
import numpy as np
import torch

from models.common import DetectMultiBackend
from utils.augmentations import letterbox
from utils.general import non_max_suppression, scale_boxes


class PersonDetector:
    def __init__(self, weights, confidence=0.45):
        self.device = torch.device('cpu')
        self.model = DetectMultiBackend(str(weights), device=self.device, fp16=False)
        self.confidence = confidence

    @torch.inference_mode()
    def detect(self, frame, region):
        # Coordinates are normalized so camera resolution changes preserve the region.
        height, width = frame.shape[:2]
        x1, y1, x2, y2 = [int(v * size) for v, size in zip(region, (width, height, width, height))]
        marked = frame.copy()
        cv2.rectangle(marked, (x1, y1), (x2, y2), (80, 170, 100), 2)
        if frame.mean() < 5 and frame.std() < 4:
            return None, marked
        resized = letterbox(frame, 640, stride=int(self.model.stride), auto=True)[0]
        tensor = torch.from_numpy(np.ascontiguousarray(resized[:, :, ::-1].transpose(2, 0, 1))).to(self.device)
        tensor = tensor.float().unsqueeze(0) / 255
        predictions = non_max_suppression(self.model(tensor), self.confidence, 0.45, classes=[0])[0]
        present = False
        if len(predictions):
            predictions[:, :4] = scale_boxes(tensor.shape[2:], predictions[:, :4], frame.shape).round()
            for box in predictions:
                left, top, right, bottom = [int(v) for v in box[:4]]
                center_x, center_y = (left + right) / 2, (top + bottom) / 2
                inside = x1 <= center_x <= x2 and y1 <= center_y <= y2
                present = present or inside
                cv2.rectangle(marked, (left, top), (right, bottom), (70, 190, 80) if inside else (150, 150, 150), 2)
                cv2.putText(marked, f'person {float(box[4]):.2f}', (left, max(20, top - 5)),
                            cv2.FONT_HERSHEY_SIMPLEX, 0.5, (70, 190, 80), 1)
        return present, marked
