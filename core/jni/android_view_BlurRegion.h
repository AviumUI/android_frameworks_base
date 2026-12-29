/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#pragma once
#include <math/HashCombine.h>

#include <functional>
#include <string_view>
#include <vector>

namespace android {

struct BlurRegionWrapper {
    float alpha = 0.0f;
    float blurRadius = 0.0f;
    float cornerRadiusTLX = 0.0f;
    float cornerRadiusTLY = 0.0f;
    float cornerRadiusTRX = 0.0f;
    float cornerRadiusTRY = 0.0f;
    float cornerRadiusBLX = 0.0f;
    float cornerRadiusBLY = 0.0f;
    float cornerRadiusBRX = 0.0f;
    float cornerRadiusBRY = 0.0f;
    float left = 0.0f;
    float top = 0.0f;
    float right = 0.0f;
    float bottom = 0.0f;

    std::vector<uint8_t> pathData;

    float vibrance = 0.0f;
    float luminanceCurve = 0.0f;
    uint32_t mixColor1 = 0;
    uint8_t mixMode1 = 0;
    uint32_t mixColor2 = 0;
    uint8_t mixMode2 = 0;

    inline bool operator==(const BlurRegionWrapper& other) const {
        return alpha == other.alpha && blurRadius == other.blurRadius &&
                cornerRadiusTLX == other.cornerRadiusTLX &&
                cornerRadiusTLY == other.cornerRadiusTLY &&
                cornerRadiusTRX == other.cornerRadiusTRX &&
                cornerRadiusTRY == other.cornerRadiusTRY &&
                cornerRadiusBLX == other.cornerRadiusBLX &&
                cornerRadiusBLY == other.cornerRadiusBLY &&
                cornerRadiusBRX == other.cornerRadiusBRX &&
                cornerRadiusBRY == other.cornerRadiusBRY && left == other.left &&
                top == other.top && right == other.right && bottom == other.bottom &&
                pathData == other.pathData && vibrance == other.vibrance &&
                luminanceCurve == other.luminanceCurve && mixColor1 == other.mixColor1 &&
                mixMode1 == other.mixMode1 && mixColor2 == other.mixColor2 &&
                mixMode2 == other.mixMode2;
    }

    inline bool operator!=(const BlurRegionWrapper& other) const {
        return !(*this == other);
    }
};

} // namespace android

namespace std {
template <>
struct hash<android::BlurRegionWrapper> {
    size_t operator()(const android::BlurRegionWrapper& region) const {
        std::string_view sv(reinterpret_cast<const char*>(region.pathData.data()),
                            region.pathData.size());
        return android::hashCombine(region.alpha, region.blurRadius, region.cornerRadiusTLX,
                                    region.cornerRadiusTLY, region.cornerRadiusTRX,
                                    region.cornerRadiusTRY, region.cornerRadiusBLX,
                                    region.cornerRadiusBLY, region.cornerRadiusBRX,
                                    region.cornerRadiusBRY, region.left, region.top, region.right,
                                    region.bottom, std::hash<std::string_view>{}(sv),
                                    region.vibrance, region.luminanceCurve, region.mixColor1,
                                    region.mixMode1, region.mixColor2, region.mixMode2);
    }
};
} // namespace std
