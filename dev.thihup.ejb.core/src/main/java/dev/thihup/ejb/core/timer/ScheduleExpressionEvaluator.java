package dev.thihup.ejb.core.timer;

import jakarta.ejb.ScheduleExpression;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.BitSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Evaluates Jakarta Enterprise Beans 4.0 {@link ScheduleExpression} calendar schedules (Spec 18.2.1.2).
 */
public final class ScheduleExpressionEvaluator {

    private static final int MAX_SEARCH_YEARS = 50;
    private static final Pattern ORDINAL_DAY_PATTERN =
            Pattern.compile("^(1st|2nd|3rd|4th|5th|last)\\s+([a-z0-7]+)$", Pattern.CASE_INSENSITIVE);

    private static final Map<String, Integer> MONTH_NAMES = Map.ofEntries(
            Map.entry("jan", 1), Map.entry("feb", 2), Map.entry("mar", 3),
            Map.entry("apr", 4), Map.entry("may", 5), Map.entry("jun", 6),
            Map.entry("jul", 7), Map.entry("aug", 8), Map.entry("sep", 9),
            Map.entry("oct", 10), Map.entry("nov", 11), Map.entry("dec", 12)
    );

    private static final Map<String, Integer> DOW_NAMES = Map.ofEntries(
            Map.entry("sun", 0), Map.entry("mon", 1), Map.entry("tue", 2),
            Map.entry("wed", 3), Map.entry("thu", 4), Map.entry("fri", 5),
            Map.entry("sat", 6)
    );

    private ScheduleExpressionEvaluator() {
    }

    /**
     * Validates a {@link ScheduleExpression} and returns a compiled evaluator if valid.
     *
     * @throws IllegalArgumentException if any field has invalid syntax or out-of-range values
     */
    public static CompiledSchedule compile(ScheduleExpression expression) {
        if (expression == null) {
            throw new IllegalArgumentException("ScheduleExpression must not be null");
        }

        TimeFieldMatcher seconds = parseNumericField(requireNonBlank(expression.getSecond(), "second"), 0, 59, null, false, "second");
        TimeFieldMatcher minutes = parseNumericField(requireNonBlank(expression.getMinute(), "minute"), 0, 59, null, false, "minute");
        TimeFieldMatcher hours = parseNumericField(requireNonBlank(expression.getHour(), "hour"), 0, 23, null, false, "hour");
        DayOfMonthMatcher dayOfMonth = parseDayOfMonth(requireNonBlank(expression.getDayOfMonth(), "dayOfMonth"));
        TimeFieldMatcher months = parseNumericField(requireNonBlank(expression.getMonth(), "month"), 1, 12, MONTH_NAMES, false, "month");
        TimeFieldMatcher dayOfWeek = parseNumericField(requireNonBlank(expression.getDayOfWeek(), "dayOfWeek"), 0, 6, DOW_NAMES, true, "dayOfWeek");
        YearMatcher years = parseYear(requireNonBlank(expression.getYear(), "year"));

        ZoneId zoneId = resolveZone(expression.getTimezone());
        Instant start = expression.getStart() != null ? expression.getStart().toInstant() : null;
        Instant end = expression.getEnd() != null ? expression.getEnd().toInstant() : null;

        return new CompiledSchedule(seconds, minutes, hours, dayOfMonth, months, dayOfWeek, years, zoneId, start, end);
    }

    public static Optional<Instant> nextTimeout(ScheduleExpression expression, Instant after) {
        return compile(expression).nextTimeout(after);
    }

    private static ZoneId resolveZone(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(timezone.trim());
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid schedule timezone: " + timezone, ex);
        }
    }

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("ScheduleExpression field '" + fieldName + "' must not be null or blank");
        }
        return value.trim();
    }

    private static TimeFieldMatcher parseNumericField(String raw,
                                                      int min,
                                                      int max,
                                                      Map<String, Integer> namedValues,
                                                      boolean dayOfWeekMode,
                                                      String fieldName) {
        if ("*".equals(raw)) {
            return TimeFieldMatcher.any(min, max);
        }
        BitSet allowed = new BitSet(max + 1);
        for (String token : raw.split(",")) {
            String part = token.trim();
            if (part.isEmpty()) {
                throw new IllegalArgumentException("Empty token in " + fieldName + ": " + raw);
            }
            if (part.contains("/")) {
                String[] slashParts = part.split("/", -1);
                if (slashParts.length != 2 || slashParts[0].isBlank() || slashParts[1].isBlank()) {
                    throw new IllegalArgumentException("Invalid increment syntax in " + fieldName + ": " + part);
                }
                int step = parseStrictInt(slashParts[1].trim(), fieldName);
                if (step <= 0) {
                    throw new IllegalArgumentException("Increment step must be positive in " + fieldName + ": " + part);
                }
                String basePart = slashParts[0].trim();
                int start = "*".equals(basePart) ? min : parseValue(basePart, min, max, namedValues, dayOfWeekMode, fieldName);
                for (int v = start; v <= max; v += step) {
                    allowed.set(v);
                }
            } else if (part.contains("-")) {
                String[] rangeParts = part.split("-", -1);
                if (rangeParts.length != 2 || rangeParts[0].isBlank() || rangeParts[1].isBlank()) {
                    throw new IllegalArgumentException("Invalid range in " + fieldName + ": " + part);
                }
                int start = parseValue(rangeParts[0].trim(), min, max, namedValues, dayOfWeekMode, fieldName);
                int end = parseValue(rangeParts[1].trim(), min, max, namedValues, dayOfWeekMode, fieldName);
                if (start <= end) {
                    for (int v = start; v <= end; v++) {
                        allowed.set(v);
                    }
                } else {
                    for (int v = start; v <= max; v++) {
                        allowed.set(v);
                    }
                    for (int v = min; v <= end; v++) {
                        allowed.set(v);
                    }
                }
            } else if ("*".equals(part)) {
                allowed.set(min, max + 1);
            } else {
                allowed.set(parseValue(part, min, max, namedValues, dayOfWeekMode, fieldName));
            }
        }
        if (allowed.isEmpty()) {
            throw new IllegalArgumentException("No matching values in " + fieldName + ": " + raw);
        }
        return new TimeFieldMatcher(false, allowed);
    }

    private static int parseValue(String token,
                                  int min,
                                  int max,
                                  Map<String, Integer> namedValues,
                                  boolean dayOfWeekMode,
                                  String fieldName) {
        String normalized = token.toLowerCase(Locale.ROOT);
        if (namedValues != null && namedValues.containsKey(normalized)) {
            return namedValues.get(normalized);
        }
        int val = parseStrictInt(token, fieldName);
        if (dayOfWeekMode && val == 7) {
            return 0;
        }
        if (val < min || val > max) {
            throw new IllegalArgumentException(
                    "Value out of range [" + min + ".." + max + "] for " + fieldName + ": " + token);
        }
        return val;
    }

    private static int parseStrictInt(String token, String fieldName) {
        try {
            return Integer.parseInt(token);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid value '" + token + "' in " + fieldName, ex);
        }
    }

    private static DayOfMonthMatcher parseDayOfMonth(String raw) {
        if ("*".equals(raw)) {
            return DayOfMonthMatcher.any();
        }
        String[] tokens = raw.split(",");
        java.util.List<DayRule> rules = new java.util.ArrayList<>(tokens.length);
        for (String token : tokens) {
            String part = token.trim();
            if (part.isEmpty()) {
                throw new IllegalArgumentException("Empty token in dayOfMonth: " + raw);
            }
            if ("*".equals(part)) {
                rules.add(date -> true);
                continue;
            }
            if ("last".equalsIgnoreCase(part)) {
                rules.add(date -> date.getDayOfMonth() == date.lengthOfMonth());
                continue;
            }
            Matcher ordinalMatcher = ORDINAL_DAY_PATTERN.matcher(part);
            if (ordinalMatcher.matches()) {
                String ordinalStr = ordinalMatcher.group(1).toLowerCase(Locale.ROOT);
                int targetDow = parseValue(ordinalMatcher.group(2), 0, 6, DOW_NAMES, true, "dayOfMonth");
                if ("last".equals(ordinalStr)) {
                    rules.add(date -> {
                        int dow = date.getDayOfWeek().getValue() % 7;
                        return dow == targetDow && date.getDayOfMonth() > date.lengthOfMonth() - 7;
                    });
                } else {
                    int nth = ordinalStr.charAt(0) - '0';
                    rules.add(date -> {
                        int dow = date.getDayOfWeek().getValue() % 7;
                        int dom = date.getDayOfMonth();
                        return dow == targetDow && ((dom - 1) / 7) + 1 == nth;
                    });
                }
                continue;
            }
            if (part.contains("/")) {
                String[] slashParts = part.split("/", -1);
                if (slashParts.length != 2 || slashParts[0].isBlank() || slashParts[1].isBlank()) {
                    throw new IllegalArgumentException("Invalid increment in dayOfMonth: " + part);
                }
                int step = parseStrictInt(slashParts[1].trim(), "dayOfMonth");
                if (step <= 0) {
                    throw new IllegalArgumentException("Increment step must be positive in dayOfMonth: " + part);
                }
                String base = slashParts[0].trim();
                int start = "*".equals(base) ? 1 : parsePositiveDom(base);
                rules.add(date -> {
                    int dom = date.getDayOfMonth();
                    return dom >= start && ((dom - start) % step) == 0;
                });
                continue;
            }
            int rangeSep = findRangeDashIndex(part);
            if (rangeSep > 0) {
                int start = parseSignedDom(part.substring(0, rangeSep).trim());
                int end = parseSignedDom(part.substring(rangeSep + 1).trim());
                if (start > 0 && end > 0) {
                    rules.add(date -> {
                        int dom = date.getDayOfMonth();
                        return start <= end ? (dom >= start && dom <= end) : (dom >= start || dom <= end);
                    });
                } else if (start < 0 && end < 0 && start <= end) {
                    rules.add(date -> {
                        int s = date.lengthOfMonth() + start;
                        int e = date.lengthOfMonth() + end;
                        int dom = date.getDayOfMonth();
                        return dom >= s && dom <= e;
                    });
                } else {
                    throw new IllegalArgumentException("Unsupported dayOfMonth range: " + part);
                }
                continue;
            }
            int single = parseSignedDom(part);
            if (single > 0) {
                rules.add(date -> date.getDayOfMonth() == single);
            } else {
                rules.add(date -> date.getDayOfMonth() == (date.lengthOfMonth() + single));
            }
        }
        return new DayOfMonthMatcher(false, java.util.List.copyOf(rules));
    }

    private static int findRangeDashIndex(String part) {
        // Skip a leading minus sign (negative day-of-month like "-5" or "-7--1")
        for (int i = 1; i < part.length(); i++) {
            if (part.charAt(i) == '-') {
                return i;
            }
        }
        return -1;
    }

    private static int parsePositiveDom(String token) {
        int val = parseStrictInt(token, "dayOfMonth");
        if (val < 1 || val > 31) {
            throw new IllegalArgumentException("dayOfMonth value out of range [1..31]: " + token);
        }
        return val;
    }

    private static int parseSignedDom(String token) {
        if ("last".equalsIgnoreCase(token)) {
            return 31;
        }
        int val = parseStrictInt(token, "dayOfMonth");
        if (val == 0 || val < -7 || val > 31) {
            throw new IllegalArgumentException("dayOfMonth value out of range [-7..-1, 1..31]: " + token);
        }
        return val;
    }

    private static YearMatcher parseYear(String raw) {
        if ("*".equals(raw)) {
            return YearMatcher.any();
        }
        java.util.Set<Integer> exactYears = new java.util.HashSet<>();
        java.util.List<int[]> ranges = new java.util.ArrayList<>();
        for (String token : raw.split(",")) {
            String part = token.trim();
            if (part.isEmpty()) {
                throw new IllegalArgumentException("Empty token in year: " + raw);
            }
            if ("*".equals(part)) {
                return YearMatcher.any();
            }
            if (part.contains("-")) {
                String[] rangeParts = part.split("-", -1);
                if (rangeParts.length != 2) {
                    throw new IllegalArgumentException("Invalid year range: " + part);
                }
                int start = parseFourDigitYear(rangeParts[0].trim());
                int end = parseFourDigitYear(rangeParts[1].trim());
                if (start > end) {
                    throw new IllegalArgumentException("Year range start > end: " + part);
                }
                ranges.add(new int[]{start, end});
            } else {
                exactYears.add(parseFourDigitYear(part));
            }
        }
        return new YearMatcher(false, java.util.Set.copyOf(exactYears), java.util.List.copyOf(ranges));
    }

    private static int parseFourDigitYear(String token) {
        int year = parseStrictInt(token, "year");
        if (year < 1970 || year > 9999) {
            throw new IllegalArgumentException("Year out of range [1970..9999]: " + token);
        }
        return year;
    }

    @FunctionalInterface
    private interface DayRule {
        boolean matches(LocalDate date);
    }

    private record TimeFieldMatcher(boolean wildcard, BitSet values) {
        static TimeFieldMatcher any(int min, int max) {
            BitSet bits = new BitSet(max + 1);
            bits.set(min, max + 1);
            return new TimeFieldMatcher(true, bits);
        }

        boolean matches(int value) {
            return wildcard || values.get(value);
        }
    }

    private record DayOfMonthMatcher(boolean wildcard, java.util.List<DayRule> rules) {
        static DayOfMonthMatcher any() {
            return new DayOfMonthMatcher(true, java.util.List.of());
        }

        boolean matches(LocalDate date) {
            if (wildcard) {
                return true;
            }
            for (DayRule rule : rules) {
                if (rule.matches(date)) {
                    return true;
                }
            }
            return false;
        }
    }

    private record YearMatcher(boolean wildcard, java.util.Set<Integer> exact, java.util.List<int[]> ranges) {
        static YearMatcher any() {
            return new YearMatcher(true, java.util.Set.of(), java.util.List.of());
        }

        boolean matches(int year) {
            if (wildcard || exact.contains(year)) {
                return true;
            }
            for (int[] range : ranges) {
                if (year >= range[0] && year <= range[1]) {
                    return true;
                }
            }
            return false;
        }
    }

    public static final class CompiledSchedule {
        private final TimeFieldMatcher seconds;
        private final TimeFieldMatcher minutes;
        private final TimeFieldMatcher hours;
        private final DayOfMonthMatcher dayOfMonth;
        private final TimeFieldMatcher months;
        private final TimeFieldMatcher dayOfWeek;
        private final YearMatcher years;
        private final ZoneId zoneId;
        private final Instant start;
        private final Instant end;

        private CompiledSchedule(TimeFieldMatcher seconds,
                                 TimeFieldMatcher minutes,
                                 TimeFieldMatcher hours,
                                 DayOfMonthMatcher dayOfMonth,
                                 TimeFieldMatcher months,
                                 TimeFieldMatcher dayOfWeek,
                                 YearMatcher years,
                                 ZoneId zoneId,
                                 Instant start,
                                 Instant end) {
            this.seconds = seconds;
            this.minutes = minutes;
            this.hours = hours;
            this.dayOfMonth = dayOfMonth;
            this.months = months;
            this.dayOfWeek = dayOfWeek;
            this.years = years;
            this.zoneId = zoneId;
            this.start = start;
            this.end = end;
        }

        public ZoneId zoneId() {
            return zoneId;
        }

        public Optional<Instant> nextTimeout(Instant afterExclusive) {
            Objects.requireNonNull(afterExclusive, "Reference instant must not be null");
            Instant candidate = afterExclusive.truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
            if (start != null) {
                Instant startRounded = start.getNano() > 0
                        ? start.truncatedTo(ChronoUnit.SECONDS).plusSeconds(1)
                        : start.truncatedTo(ChronoUnit.SECONDS);
                if (startRounded.isAfter(candidate)) {
                    candidate = startRounded;
                }
            }
            if (end != null && candidate.isAfter(end)) {
                return Optional.empty();
            }

            ZonedDateTime dt = ZonedDateTime.ofInstant(candidate, zoneId);
            int maxYear = Math.min(9999, ZonedDateTime.ofInstant(afterExclusive, zoneId).getYear() + MAX_SEARCH_YEARS);
            if (end != null) {
                maxYear = Math.min(maxYear, ZonedDateTime.ofInstant(end, zoneId).getYear());
            }

            while (dt.getYear() <= maxYear) {
                if (!years.matches(dt.getYear())) {
                    dt = LocalDate.of(dt.getYear() + 1, 1, 1).atStartOfDay(zoneId);
                    continue;
                }
                if (!months.matches(dt.getMonthValue())) {
                    dt = dt.toLocalDate().withDayOfMonth(1).plusMonths(1).atStartOfDay(zoneId);
                    continue;
                }
                if (!dayMatches(dt.toLocalDate())) {
                    dt = dt.toLocalDate().plusDays(1).atStartOfDay(zoneId);
                    continue;
                }
                if (!hours.matches(dt.getHour())) {
                    dt = dt.truncatedTo(ChronoUnit.HOURS).plusHours(1);
                    continue;
                }
                if (!minutes.matches(dt.getMinute())) {
                    dt = dt.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
                    continue;
                }
                if (!seconds.matches(dt.getSecond())) {
                    dt = dt.plusSeconds(1);
                    continue;
                }

                Instant match = dt.toInstant();
                if (end != null && match.isAfter(end)) {
                    return Optional.empty();
                }
                return Optional.of(match);
            }

            return Optional.empty();
        }

        private boolean dayMatches(LocalDate date) {
            boolean domWildcard = dayOfMonth.wildcard();
            boolean dowWildcard = dayOfWeek.wildcard();
            if (domWildcard && dowWildcard) {
                return true;
            }
            int dow = date.getDayOfWeek() == DayOfWeek.SUNDAY ? 0 : date.getDayOfWeek().getValue();
            if (domWildcard) {
                return dayOfWeek.matches(dow);
            }
            if (dowWildcard) {
                return dayOfMonth.matches(date);
            }
            // Jakarta Enterprise Beans 4.0 Spec 18.2.1.2: when both dayOfMonth and dayOfWeek
            // are non-wildcard, days matching EITHER expression qualify (OR semantics).
            return dayOfMonth.matches(date) || dayOfWeek.matches(dow);
        }
    }
}
