import com.mission9lab.chessreview.engine.UciEngine;
import kotlin.Unit;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/** Run the compiled Kotlin UCI adapter against a local Stockfish executable. */
class EngineSmoke {
    public static void main(String[] args) throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        long started = System.nanoTime();
        try (UciEngine engine = new UciEngine(new File(args[0]), () -> {
            if (cancelled.get()) throw new IllegalStateException("synthetic cancellation");
            return Unit.INSTANCE;
        })) {
            engine.configure(1, 16);
            var start = engine.evaluate("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", 50);
            if (start.getCp() == null || start.getPvUci().isEmpty()) throw new AssertionError("missing evaluation/PV");
            var mate = engine.evaluate("r1bqkbnr/pppp1Qpp/2n5/4p3/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 0 4", 50);
            if (!Integer.valueOf(0).equals(mate.getMate()) || !mate.getPvUci().isEmpty()) {
                throw new AssertionError("terminal mate without PV was not parsed: " + mate);
            }
            cancelled.set(true);
            try {
                engine.evaluate("8/8/8/8/8/2k5/8/K7 w - - 0 1", 100);
                throw new AssertionError("cancellation was ignored");
            } catch (IllegalStateException expected) {
                if (!expected.getMessage().equals("synthetic cancellation")) throw expected;
            }
            System.out.println("UCI smoke passed: " + engine.getEngineName() + "; normal PV, mate 0, cancellation");
        }
        if ((System.nanoTime() - started) / 1_000_000 > 15_000) throw new AssertionError("engine close hung");
    }
}
