package in.loco;

import java.util.*;

/** TRACE evidence arithmetic and offline allocation comparisons. No payment authority. */
final class Research {
    private Research() {}

    record Signal(double weight, double reliability, double consistency) {
        Signal {
            if (!unit(weight) || !unit(reliability) || !unit(consistency))
                throw new IllegalArgumentException("Expected finite unit scores");
        }
        private static boolean unit(double x) { return x >= 0 && x <= 1; }
    }

    record Evidence(double coverage, OptionalDouble confidence, double support) {}

    // Include every applicable signal, using zero reliability when absent.
    static Evidence summarize(List<Signal> signals) {
        double total=0, seen=0, supported=0;
        for (Signal s : signals) {
            total += s.weight;
            seen += s.weight*s.reliability;
            supported += s.weight*s.reliability*s.consistency;
        }
        if (total==0) throw new IllegalArgumentException("No applicable weights");
        return new Evidence(seen/total, seen==0 ? OptionalDouble.empty()
            : OptionalDouble.of(supported/seen), supported/total);
    }

    record Span(int from, int to) {
        Span {
            if (from<1 || to<=from) throw new IllegalArgumentException("Invalid stop interval");
        }
        boolean overlaps(Span other) { return from<other.to && other.from<to; }
    }

    // Single rider, one class, prefiltered seats. Demand is a list of possible
    // future requests with equal weight. Minimize newly unavailable OD pairs.
    static Optional<String> choose(Map<String,List<Span>> seats, Span request, List<Span> demand) {
        return seats.keySet().stream()
            .filter(id -> free(seats.get(id),request))
            .min(Comparator.<String>comparingLong(id -> demand.stream()
                .filter(request::overlaps)
                .filter(future -> free(seats.get(id),future))
                .filter(future -> seats.entrySet().stream()
                    .noneMatch(e -> !e.getKey().equals(id) && free(e.getValue(),future)))
                .count()).thenComparing(Comparator.naturalOrder()));
    }

    private static boolean free(List<Span> occupied, Span request) {
        return occupied.stream().noneMatch(request::overlaps);
    }
}
