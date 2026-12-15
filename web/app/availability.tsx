import { Badge } from '@mantine/core';

import type { Availability } from '@/lib/api';

/** `unknown` is for when the availability call failed: the list still shows, and the backend decides on Borrow. */
export function AvailabilityBadge({ availability, unknown }: { availability?: Availability; unknown?: boolean }) {
  if (unknown && !availability) return <Badge color="yellow" variant="light">Availability unknown</Badge>;
  if (!availability) return null;
  return (
    <Badge color={availability.availableLicences ? 'green' : 'gray'}>
      {availability.availableLicences} of {availability.totalLicences} available
    </Badge>
  );
}
