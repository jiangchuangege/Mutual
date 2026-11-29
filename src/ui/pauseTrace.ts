/**
 * 暂停来源追踪。
 *
 * 用户反馈「房间看着看着它自己暂停」。服务端能改 action 的只有 pause()，
 * 客户端能暂停本地播放器的只有三个闸门。为了别再靠猜，这里把**每一次暂停的原因**
 * 记下来（最近 8 条），房间页会把它写到「诊断」读数里，用户截图就能定位。
 */
type PauseNote = {
  at: number;
  reason: string;
  roomState: string;
  action: string;
  seq: number;
  pos: number;
  drift: number;
};

const notes: PauseNote[] = [];

export function notePause(input: {
  reason: string;
  roomState?: string;
  action?: string;
  seq?: number;
  pos?: number;
  drift?: number;
}): void {
  notes.push({
    at: Date.now(),
    reason: input.reason,
    roomState: String(input.roomState ?? ''),
    action: String(input.action ?? ''),
    seq: Number(input.seq ?? 0),
    pos: Math.round(Number(input.pos ?? 0)),
    drift: Math.round(Number(input.drift ?? 0)),
  });
  if (notes.length > 8) notes.shift();
}

/** 给诊断页 / 房间调试读数用的一行文字 */
export function pauseTraceText(): string {
  if (notes.length === 0) return '暂停来源：无';
  return notes
    .slice(-3)
    .map((n) => {
      const t = new Date(n.at).toTimeString().slice(0, 8);
      return `${t} ${n.reason}(state=${n.roomState} act=${n.action} seq=${n.seq} pos=${n.pos} d=${n.drift})`;
    })
    .join(' | ');
}
