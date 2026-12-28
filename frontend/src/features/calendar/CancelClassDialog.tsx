import { useEffect, useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { Ban, Loader2, RotateCcw } from 'lucide-react'
import { toast } from 'sonner'
import { classCalendarApi } from '@/api/classCalendarApi'
import { FormField } from '@/components/FormField'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { formatDate } from '@/lib/dates'
import { errorMessage } from '@/lib/errors'
import type { ClassSession } from '@/types'

/** Cancel a class, or undo that. The only change allowed to a class in a past month. */
export function CancelClassDialog({ session, onClose, onSaved }: {
  session: ClassSession | null
  onClose: () => void
  /** After the class was cancelled or restored. */
  onSaved: (s: ClassSession) => void
}) {
  const [reason, setReason] = useState('')
  useEffect(() => setReason(''), [session?.id])

  const save = useMutation({
    mutationFn: (s: ClassSession) => (s.cancelled ? classCalendarApi.restore(s.id) : classCalendarApi.cancel(s.id, reason.trim() || undefined)),
    onSuccess: (s) => {
      toast.success(s.cancelled ? 'Class cancelled and taken off fees' : 'Class is back on the calendar and in fees')
      onClose()
      onSaved(s)
    },
    onError: (e) => toast.error(errorMessage(e)),
  })

  return (
    <Dialog open={!!session} onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-md" data-testid="cancel-dialog">
        {session && (
          <>
            <DialogHeader>
              <DialogTitle>{session.cancelled ? 'Cancelled class' : 'Cancel this class?'}</DialogTitle>
              <DialogDescription>
                {session.classGroupName}, {formatDate(session.date, 'EEE, MMM d, yyyy')}, {session.startTime}–{session.endTime}
                {session.studentNames && ` (only ${session.studentNames.join(', ')})`}
              </DialogDescription>
            </DialogHeader>
            {session.cancelled ? (
              <div className="space-y-2 text-sm">
                {session.cancelReason && <p>Reason: {session.cancelReason}</p>}
                <p className="text-muted-foreground">This class isn't billed. Undo puts it back in attendance and on the fees of the students it was for.</p>
              </div>
            ) : (
              <div className="space-y-3">
                <ul className="list-disc space-y-1 pl-5 text-sm text-muted-foreground">
                  <li>It stays on the calendar, crossed out, and you can undo this.</li>
                  <li>It comes off the fees of every student it was for, and no longer counts as an absence.</li>
                  <li>Payments don't change. Anyone who already paid for it will show a credit for that month.</li>
                </ul>
                <FormField id="cancel-reason" label="Reason (optional)">
                  <Input id="cancel-reason" maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} placeholder="e.g. Snow day" data-testid="cancel-reason" />
                </FormField>
              </div>
            )}
            <DialogFooter className="gap-2">
              <Button type="button" variant="outline" onClick={onClose}>Close</Button>
              <Button variant={session.cancelled ? 'default' : 'destructive'} disabled={save.isPending} onClick={() => save.mutate(session)} data-testid="cancel-confirm">
                {save.isPending ? <Loader2 className="animate-spin" /> : session.cancelled ? <RotateCcw /> : <Ban />}
                {session.cancelled ? 'Undo cancellation' : 'Cancel class'}
              </Button>
            </DialogFooter>
          </>
        )}
      </DialogContent>
    </Dialog>
  )
}
