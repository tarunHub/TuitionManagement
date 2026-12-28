import { useQuery } from '@tanstack/react-query'
import { studentsApi } from '@/api/studentsApi'
import { errorMessage } from '@/lib/errors'
import { cn } from '@/lib/utils'

/** null = the whole batch (including students who join it later); otherwise only these students. */
export type StudentSelection = number[] | null

export function useBatchStudents(groupId: number | null) {
  return useQuery({
    queryKey: ['students', 'class-picker', groupId],
    queryFn: () => studentsApi.list({ groupId: groupId!, status: 'ACTIVE', size: 200, sort: 'fullName' }),
    enabled: groupId !== null,
  })
}

/**
 * Which students of the batch a class is for. Everyone is ticked to start with; ticking everyone means
 * "the whole batch". Students in {@code taken} are in another class that day (id → its start time) and can't be picked.
 */
export function StudentPicker({ groupId, value, onChange, error, taken }: {
  groupId: number | null
  value: StudentSelection
  onChange: (v: StudentSelection) => void
  error?: string
  taken?: Map<number, string>
}) {
  const q = useBatchStudents(groupId)
  if (groupId === null) return null

  const students = q.data?.content ?? []
  const isTicked = (id: number) => value === null || value.includes(id)
  const ticked = students.filter((s) => isTicked(s.id)).length
  const toggle = (id: number, on: boolean) => {
    const next = students.map((s) => s.id).filter((x) => (x === id ? on : isTicked(x)))
    onChange(next.length === students.length ? null : next)
  }

  return (
    <fieldset className="min-w-0 space-y-1.5 sm:col-span-2" data-testid="student-picker">
      <legend className="text-sm font-medium">Students</legend>
      {q.isLoading ? (
        <p className="text-sm text-muted-foreground">Loading students…</p>
      ) : q.isError ? (
        <p role="alert" className="text-sm text-destructive">{errorMessage(q.error)}</p>
      ) : students.length === 0 ? (
        <p className="text-sm text-muted-foreground">No active students in this batch yet.</p>
      ) : (
        <>
          <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-sm">
            <span className="mr-auto text-muted-foreground" role="status" data-testid="student-count">
              {value === null ? `Whole batch (${students.length})` : `${ticked} of ${students.length} selected`}
            </span>
            <button type="button" className="text-primary underline-offset-2 hover:underline" onClick={() => onChange(null)} data-testid="students-all">Select all</button>
            <button type="button" className="text-primary underline-offset-2 hover:underline" onClick={() => onChange([])} data-testid="students-none">Clear</button>
          </div>
          <div className="grid max-h-44 gap-x-3 overflow-y-auto rounded-md border p-2 sm:grid-cols-2">
            {students.map((s) => (
              <label key={s.id} className={cn('flex min-w-0 items-center gap-2 rounded px-1 py-1 text-sm', taken?.has(s.id) ? 'text-muted-foreground' : 'cursor-pointer hover:bg-muted')}>
                <input type="checkbox" disabled={taken?.has(s.id)} checked={isTicked(s.id)} onChange={(e) => toggle(s.id, e.target.checked)} data-testid={`student-${s.studentCode}`} />
                <span className="truncate">{s.fullName}</span>
                {taken?.has(s.id) && <span className="ml-auto shrink-0 text-xs">in {taken.get(s.id)} class</span>}
              </label>
            ))}
          </div>
          {error ? (
            <p role="alert" className="text-xs font-medium text-destructive" data-testid="error-students">{error}</p>
          ) : value !== null && (
            <p className="text-xs text-muted-foreground">Students left out stay in the batch, but aren't scheduled, billed or reminded for this class.</p>
          )}
        </>
      )}
    </fieldset>
  )
}
