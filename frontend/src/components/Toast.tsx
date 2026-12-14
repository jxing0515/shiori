interface ToastProps {
  text: string
  onDone: () => void
}

/** 不用 opacity/transform 做进出场：位移与透明会把文字提升为合成层，退回灰度 AA */
export function Toast({ text, onDone }: ToastProps) {
  return (
    <div className="toast" role="status" onClick={onDone}>
      {text}
    </div>
  )
}
