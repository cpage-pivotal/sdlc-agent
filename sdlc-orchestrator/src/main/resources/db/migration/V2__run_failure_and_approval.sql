-- What the UI shows of a run without replaying its events (3g).
-- status also takes DISCARDED: a failed, cancelled or waiting run ended for good by its owner.

-- JSON: the FailureReason {code, message} of a FAILED run; cleared when it goes on.
ALTER TABLE runs ADD COLUMN failure TEXT;

-- JSON: the ApprovalPacket of the last stop for approval: what the approver decides on.
ALTER TABLE runs ADD COLUMN approval TEXT;
