import { Badge } from '@mantine/core';

import type { Availability } from '@/lib/api';

export function AvailabilityBadge({ availability }: { availability?: Availability }) {
  if (!availability) return null;
  return (
    <Badge color={availability.availableLicences ? 'green' : 'gray'}>
      {availability.availableLicences} of {availability.totalLicences} available
    </Badge>
  );
}
