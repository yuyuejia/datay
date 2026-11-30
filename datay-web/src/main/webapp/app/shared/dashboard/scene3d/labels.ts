export interface Scene3DProjectedPoint {
  id: string;
  /** 锚点在画布内的 CSS 像素坐标。 */
  x: number;
  y: number;
  visible: boolean;
  /** 每个 POI 的标签偏移，来自 scene3d.pois[].offset。 */
  offset?: [number, number];
}

export interface Scene3DLabelLayout {
  id: string;
  anchorX: number;
  anchorY: number;
  x: number;
  y: number;
  width: number;
  height: number;
  visible: boolean;
  lineX1: number;
  lineY1: number;
  lineX2: number;
  lineY2: number;
}

export interface Scene3DLabelLayoutOptions {
  width?: number;
  height?: number;
  margin?: number;
  gap?: number;
}

const DEFAULTS = {
  width: 168,
  height: 46,
  margin: 8,
  gap: 22,
};

const clamp = (value: number, min: number, max: number): number => Math.min(max, Math.max(min, value));

/**
 * 把投影后的锚点排成标签：默认放在锚点上方，支持每个 POI 的像素偏移，并钳制在画布内。
 *
 * <p>纯函数，便于单测；引擎只负责把世界坐标投影成屏幕坐标。
 */
export function layoutScene3DLabels(
  points: Scene3DProjectedPoint[],
  viewport: { width: number; height: number },
  options: Scene3DLabelLayoutOptions = {},
): Scene3DLabelLayout[] {
  const width = options.width ?? DEFAULTS.width;
  const height = options.height ?? DEFAULTS.height;
  const margin = options.margin ?? DEFAULTS.margin;
  const gap = options.gap ?? DEFAULTS.gap;
  if (viewport.width <= 0 || viewport.height <= 0) {
    return [];
  }

  const placed: Array<{ x: number; y: number; width: number; height: number }> = [];
  return points.map(point => {
    const [offsetX, offsetY] = point.offset ?? [-width / 2, -(height + gap)];
    let x = clamp(point.x + offsetX, margin, Math.max(margin, viewport.width - width - margin));
    let y = clamp(point.y + offsetY, margin, Math.max(margin, viewport.height - height - margin));

    // 简单避让：与已放置标签重叠时向下错开，超出底部后换到右侧一列。
    if (point.visible) {
      for (let attempt = 0; attempt < 8; attempt += 1) {
        const collides = placed.some(
          item => x < item.x + item.width + 4 && x + width + 4 > item.x && y < item.y + item.height + 4 && y + height + 4 > item.y,
        );
        if (!collides) {
          break;
        }
        y += height + 4;
        if (y > viewport.height - height - margin) {
          y = margin;
          x = clamp(x + width + 8, margin, Math.max(margin, viewport.width - width - margin));
        }
      }
      placed.push({ x, y, width, height });
    }

    const labelCenterY = y + height / 2;
    // 锚点在标签上方时连到标签顶边，否则连到底边。
    const anchorAboveLabel = point.y <= labelCenterY;
    const lineX2 = clamp(point.x, x, x + width);
    const lineY2 = anchorAboveLabel ? y : y + height;
    return {
      id: point.id,
      anchorX: point.x,
      anchorY: point.y,
      x,
      y,
      width,
      height,
      visible: point.visible,
      lineX1: point.x,
      lineY1: point.y,
      lineX2,
      lineY2,
    };
  });
}

/** 世界坐标不可见时也返回 hidden 记录，方便上层统一渲染。 */
export function hideScene3DLabels(points: Scene3DProjectedPoint[], viewport: { width: number; height: number }): Scene3DLabelLayout[] {
  return layoutScene3DLabels(
    points.map(point => ({ ...point, visible: false })),
    viewport,
  );
}
