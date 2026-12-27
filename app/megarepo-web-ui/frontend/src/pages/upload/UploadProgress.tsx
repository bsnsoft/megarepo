export default function UploadProgress({ percent, name }: { percent: number; name: string }) {
  return (
    <div>
      <div className="mb-1 flex justify-between gap-3 text-xs text-gray-600">
        <span className="min-w-0 truncate">{percent < 100 ? `Uploading ${name}` : `Storing ${name}`}</span>
        <span className="tabular-nums">{percent} %</span>
      </div>
      <div
        role="progressbar"
        aria-label={`Upload of ${name}`}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={percent}
        className="h-2 overflow-hidden rounded-full bg-gray-200"
      >
        <div className="h-full bg-blue-600 transition-[width] duration-300" style={{ width: `${percent}%` }} />
      </div>
    </div>
  );
}
