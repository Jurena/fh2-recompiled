#version 460

//============================================================================================================
//
//                  Copyright (c) 2025, Qualcomm Innovation Center, Inc. All rights reserved.
//                              SPDX-License-Identifier: BSD-3-Clause
//
// Adapted from SnapdragonGameStudios/snapdragon-gsr (sgsr/v1/include/glsl/sgsr1_shader_mobile.frag)
// for ReXGlue's Vulkan presenter (separate texture/sampler, push constants, single-pass spatial upscale).
//============================================================================================================

layout(push_constant) uniform SgsrConstants {
  layout(offset = 16) ivec2 output_offset;
  vec2 output_size_inv;
  vec2 input_size;
  vec2 input_size_inv;
  float edge_sharpness;
} constants;

layout(set = 0, binding = 0) uniform texture2D guest_output_tex;
layout(set = 0, binding = 1) uniform sampler guest_output_sampler;

layout(location = 0) out vec4 color_out;

float fastLanczos2(float x) {
  float wA = x - 4.0;
  float wB = x * wA - wA;
  wA *= wA;
  return wB * wA;
}

vec2 weightY(float dx, float dy, float c, float std) {
  float x = ((dx * dx) + (dy * dy)) * 0.55 + clamp(abs(c) * std, 0.0, 1.0);
  float w = fastLanczos2(x);
  return vec2(w, w * c);
}

void main() {
  const float edgeThreshold = 8.0 / 255.0;
  const float edgeSharpness = constants.edge_sharpness;
  const int mode = 1;  // Green channel luminance proxy (OperationMode 1: RGBA).

  vec2 uv = (vec2(ivec2(gl_FragCoord.xy) - constants.output_offset) + 0.5) *
            constants.output_size_inv;

  vec4 color;
  color.xyz = textureLod(sampler2D(guest_output_tex, guest_output_sampler), uv, 0.0).xyz;

  vec2 imgCoord = (uv * constants.input_size) + vec2(-0.5, 0.5);
  vec2 imgCoordPixel = floor(imgCoord);
  vec2 coord = imgCoordPixel * constants.input_size_inv;
  vec2 pl = imgCoord - imgCoordPixel;
  vec4 left = textureGather(sampler2D(guest_output_tex, guest_output_sampler), coord, mode);

  float edgeVote = abs(left.z - left.y) + abs(color.g - left.y) + abs(color.g - left.z);
  if (edgeVote > edgeThreshold) {
    coord.x += constants.input_size_inv.x;

    vec4 right = textureGather(sampler2D(guest_output_tex, guest_output_sampler),
                               coord + vec2(constants.input_size_inv.x, 0.0), mode);
    vec4 upDown;
    upDown.xy = textureGather(sampler2D(guest_output_tex, guest_output_sampler),
                              coord + vec2(0.0, -constants.input_size_inv.y), mode).wz;
    upDown.zw = textureGather(sampler2D(guest_output_tex, guest_output_sampler),
                              coord + vec2(0.0, constants.input_size_inv.y), mode).yx;

    float mean = (left.y + left.z + right.x + right.w) * 0.25;
    left -= vec4(mean);
    right -= vec4(mean);
    upDown -= vec4(mean);
    color.w = color.g - mean;

    float sum =
        (((((abs(left.x) + abs(left.y)) + abs(left.z)) + abs(left.w)) +
          (((abs(right.x) + abs(right.y)) + abs(right.z)) + abs(right.w))) +
         (((abs(upDown.x) + abs(upDown.y)) + abs(upDown.z)) + abs(upDown.w)));
    if (sum > 0.0) {
      float std = 2.181818 / sum;

      vec2 aWY = weightY(pl.x, pl.y + 1.0, upDown.x, std);
      aWY += weightY(pl.x - 1.0, pl.y + 1.0, upDown.y, std);
      aWY += weightY(pl.x - 1.0, pl.y - 2.0, upDown.z, std);
      aWY += weightY(pl.x, pl.y - 2.0, upDown.w, std);
      aWY += weightY(pl.x + 1.0, pl.y - 1.0, left.x, std);
      aWY += weightY(pl.x, pl.y - 1.0, left.y, std);
      aWY += weightY(pl.x, pl.y, left.z, std);
      aWY += weightY(pl.x + 1.0, pl.y, left.w, std);
      aWY += weightY(pl.x - 1.0, pl.y - 1.0, right.x, std);
      aWY += weightY(pl.x - 2.0, pl.y - 1.0, right.y, std);
      aWY += weightY(pl.x - 2.0, pl.y, right.z, std);
      aWY += weightY(pl.x - 1.0, pl.y, right.w, std);

      float finalY = abs(aWY.x) > 1e-6 ? (aWY.y / aWY.x) : color.w;

      float maxY = max(max(left.y, left.z), max(right.x, right.w));
      float minY = min(min(left.y, left.z), min(right.x, right.w));
      finalY = clamp(edgeSharpness * finalY, minY, maxY);

      float deltaY = clamp(finalY - color.w, -23.0 / 255.0, 23.0 / 255.0);
      color.xyz = clamp(color.xyz + deltaY, 0.0, 1.0);
    }
  }

  color.w = 1.0;
  color_out = color;
}
