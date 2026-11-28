/**
 * 画质增强（原生 GPU 后处理）——JS 侧入口。
 *
 * 这套东西存在的唯一原因：`expo-video` 不暴露视频画面层，任何锐化/超分都挂不上去。
 * 这里自己持有一个 Media3 播放视图，用 `setVideoEffects` 在 GPU 上过滤镜：
 * 不解码两次、不额外下载，就是把已经解出来的帧在 GPU 上处理一遍。
 *
 * 档位 level：
 *   0 = 原画（不加任何效果）
 *   1 = 增强（对比度 + 饱和度）
 *   2 = 增强更强（M1c 会在这里追加 CAS 锐化/去块，M3 追加 Anime4K 超分）
 */
import { requireNativeModule } from 'expo-modules-core';
import type { EventSubscription } from 'expo-modules-core';
import React from 'react';
import { View, type ViewProps } from 'react-native';

type XmEnhanceNative = {
  isSupported(): boolean;
  recommendLevel(): number;
  gpuName(): string;
};

let native: XmEnhanceNative | null = null;
try {
  native = requireNativeModule<XmEnhanceNative>('XmEnhance');
} catch {
  native = null;
}

export function enhanceAvailable(): boolean {
  try {
    return native?.isSupported() ?? false;
  } catch {
    return false;
  }
}

/** 0 关 / 1 锐化 / 2 超分 —— 按设备能力给建议档位 */
export function recommendEnhanceLevel(): number {
  try {
    return native?.recommendLevel() ?? 1;
  } catch {
    return 1;
  }
}

export function gpuName(): string {
  try {
    return native?.gpuName() ?? '';
  } catch {
    return '';
  }
}

export type ProgressEvent = {
  positionMs: number;
  durationMs: number;
  playing: boolean;
  buffering: boolean;
};

type NativeViewProps = ViewProps & {
  uri?: string | null;
  enhanceLevel?: number;
  onProgress?: (event: { nativeEvent: ProgressEvent }) => void;
  onPlaybackState?: (event: { nativeEvent: { state: number; playing: boolean } }) => void;
};

/** 原生播放视图（拿不到就退回普通 View，绝不因为缺模块白屏） */
const NativeView: React.ComponentType<NativeViewProps> | null = (() => {
  try {
    // expo-modules-core 的视图工厂（不同 SDK 导出名略有差异，取到哪个用哪个）
    const core = require('expo-modules-core') as {
      requireNativeViewManager?: (m: string, v: string) => React.ComponentType<NativeViewProps>;
    };
    return core.requireNativeViewManager?.('XmEnhance', 'EnhancePlayerView') ?? null;
  } catch {
    return null;
  }
})();

export const EnhancePlayer = React.forwardRef<
  {
    play: () => Promise<void>;
    pause: () => Promise<void>;
    seekToMs: (ms: number) => Promise<void>;
    setRate: (rate: number) => Promise<void>;
    positionMs: () => Promise<number>;
  },
  NativeViewProps
>(function EnhancePlayer(props, ref) {
  const inner = React.useRef<unknown>(null);
  React.useImperativeHandle(
    ref,
    () => ({
      play: async () => {
        const v = inner.current as { playNow?: () => Promise<void> } | null;
        await v?.playNow?.();
      },
      pause: async () => {
        const v = inner.current as { pauseNow?: () => Promise<void> } | null;
        await v?.pauseNow?.();
      },
      seekToMs: async (ms: number) => {
        const v = inner.current as { seekToMs?: (m: number) => Promise<void> } | null;
        await v?.seekToMs?.(ms);
      },
      setRate: async (rate: number) => {
        const v = inner.current as { setPlaybackRate?: (r: number) => Promise<void> } | null;
        await v?.setPlaybackRate?.(rate);
      },
      positionMs: async () => {
        const v = inner.current as { currentPositionMs?: () => Promise<number> } | null;
        return (await v?.currentPositionMs?.()) ?? 0;
      },
    }),
    [],
  );

  if (!NativeView) return React.createElement(View, props as ViewProps);
  return React.createElement(NativeView as React.ComponentType<Record<string, unknown>>, {
    ...(props as unknown as Record<string, unknown>),
    ref: inner,
  });
});

export type { EventSubscription };
