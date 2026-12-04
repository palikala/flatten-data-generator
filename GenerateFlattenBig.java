import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * Generates sample source data for the flatten schema as CSV files (no database needed).
 * Made-up auto insurance data: same tables, columns and value patterns as etl-temporal-proj/sql/flatten/data.
 *
 * Run (JDK 21, no compile step needed):
 *     java GenerateFlattenBig.java <output folder> [number of policies]
 * Examples:
 *     java GenerateFlattenBig.java /Users/me/Desktop/flatten_big
 *     java GenerateFlattenBig.java C:\data\flatten_big 285714
 *
 * Default: 285,714 policies, which gives 999,999 policy_history rows (1 to 6 transactions per policy),
 * 1,809,522 vehicle rows and 9,238,086 coverage rows (about 640 MB in all).
 *
 * Files written: policy_history.csv, vehicle.csv, coverage.csv, producer.csv, cov_type.csv
 * (header line, comma separated, "\n" line endings on every operating system).
 *
 * Every 2,000th policy at a fixed offset gets a planted problem, so the ETL reject rules have something to find:
 *   unknown producer P999, transaction type 'Rewrite', first transaction 'Policy Change',
 *   vehicle model year 'N/A', coverage code 'GAP', BI premium 'N/A'.
 */
public class GenerateFlattenBig {

    // ---------------------------------------------------------------- settings
    static final int DEFAULT_POLICIES = 285_714;
    static final LocalDate BASE_DATE = LocalDate.of(2020, 1, 1);
    static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");

    // Transaction type spellings: three source "families" for New Business / Policy Change / Renewal
    static final String[][] FAMILIES = {
            {"NB", "PC", "RN"},
            {"New Business", "Policy Change", "Renewal"},
            {"Submission", "Endorsement", "RENEW"}
    };
    // Kind of transaction k = 1..6 of a policy
    static final String[] PATTERN = {"NB", "PC", "RN", "PC", "PC", "RN"};
    static final String[] PC_REASONS = {"Change deductible", "Change address", "Change coverage", "Add driver", "Change address"};
    static final String[][] CARS = {{"TOYOTA", "Camry"}, {"Ford", "F-150"}, {"SUBARU", "Outback"}, {"Honda", "Civic"}, {"toyota", "Corolla"}};
    // Number of vehicles of a policy, by policy number % 6
    static final int[] VEHICLES_PER_POLICY = {1, 1, 1, 2, 2, 3};

    // Planted problems: policy number % 2000 == offset
    static final int BAD_PRODUCER = 103;   // producer P999 on every transaction
    static final int BAD_REWRITE = 608;    // transaction 2 has type 'Rewrite' (only if the policy has 2+ transactions)
    static final int BAD_FIRST_PC = 710;   // first transaction is 'Policy Change'
    static final int BAD_MODEL_YR = 1499;  // model year 'N/A' on every vehicle row
    static final int BAD_GAP = 1777;       // COMP coverage code replaced by 'GAP'
    static final int BAD_PREMIUM = 1301;   // BI premium 'N/A' in the last transaction

    // ---------------------------------------------------------------- counters
    static long histories = 0;
    static long vehicleRows = 0;
    static long coverageRows = 0;
    static int badProducer = 0, badRewrite = 0, badFirstPc = 0, badModelYr = 0, badGap = 0, badPremium = 0;

    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.out.println("Usage: java GenerateFlattenBig.java <output folder> [number of policies]");
            return;
        }
        Path out = Path.of(args[0]);
        int policies = DEFAULT_POLICIES;
        if (args.length > 1) {
            policies = Integer.parseInt(args[1]);
        }
        Files.createDirectories(out);
        long start = System.currentTimeMillis();

        BufferedWriter ph = writer(out.resolve("policy_history.csv"));
        BufferedWriter vf = writer(out.resolve("vehicle.csv"));
        BufferedWriter cf = writer(out.resolve("coverage.csv"));
        try {
            ph.write("policy_no,history_id,txn_type,term_no,txn_eff_dt,period_eff_dt,period_exp_dt,producer_cd,product_cd,change_reason,total_prem,prem_change_amt\n");
            vf.write("policy_no,history_id,veh_id,vin,model_yr,make,model\n");
            cf.write("policy_no,history_id,coverage_id,veh_id,cov_cd,limit_amt,deduct_amt,prem_amt\n");

            for (int n = 1; n <= policies; n++) {
                writePolicy(n, ph, vf, cf);
                if (n % 50_000 == 0) {
                    System.out.println("  " + n + " policies written ...");
                }
            }
        } finally {
            ph.close();
            vf.close();
            cf.close();
        }
        writeProducers(out.resolve("producer.csv"));
        writeCoverageTypes(out.resolve("cov_type.csv"));

        System.out.println("Done in " + (System.currentTimeMillis() - start) / 1000 + " s, files in " + out.toAbsolutePath());
        System.out.println("  policies       " + policies);
        System.out.println("  policy_history " + histories);
        System.out.println("  vehicle        " + vehicleRows);
        System.out.println("  coverage       " + coverageRows);
        System.out.println("  planted problems (policies): producer " + badProducer + ", rewrite " + badRewrite
                + ", first_pc " + badFirstPc + ", model_yr " + badModelYr + ", gap " + badGap + ", premium " + badPremium
                + ", total " + (badProducer + badRewrite + badFirstPc + badModelYr + badGap + badPremium));
    }

    /** All rows of one policy: its transactions, and per transaction its vehicles and coverages. */
    static void writePolicy(int n, BufferedWriter ph, BufferedWriter vf, BufferedWriter cf) throws IOException {
        String policyNo = String.format("PA%08d", n);
        int transactions = (n - 1) % 6 + 1;
        String[] family = FAMILIES[n % 3];

        // Which planted problem (if any) this policy gets
        int m = n % 2000;
        boolean isBadProducer = (m == BAD_PRODUCER);
        boolean isRewrite = (m == BAD_REWRITE && transactions >= 2);
        boolean isFirstPc = (m == BAD_FIRST_PC);
        boolean isBadModel = (m == BAD_MODEL_YR);
        boolean isGap = (m == BAD_GAP);
        boolean isBadPremium = (m == BAD_PREMIUM);
        if (isBadProducer) badProducer++;
        if (isRewrite) badRewrite++;
        if (isFirstPc) badFirstPc++;
        if (isBadModel) badModelYr++;
        if (isGap) badGap++;
        if (isBadPremium) badPremium++;

        String producer = isBadProducer ? "P999" : String.format("P%03d", (n - 1) % 20 + 1);

        // The policy's vehicles (the same vehicles in every transaction)
        int vehicleCount = VEHICLES_PER_POLICY[n % 6];
        long[] vehIds = new long[vehicleCount];
        String[] vins = new String[vehicleCount];
        String[] years = new String[vehicleCount];
        String[] makes = new String[vehicleCount];
        String[] models = new String[vehicleCount];
        for (int j = 1; j <= vehicleCount; j++) {
            long vehId = (long) n * 10 + j;
            vehIds[j - 1] = vehId;
            vins[j - 1] = String.format("1HG%014d", vehId);
            years[j - 1] = isBadModel ? "N/A" : String.valueOf(2010 + (n + j) % 14);
            makes[j - 1] = CARS[(n + j) % 5][0];
            models[j - 1] = CARS[(n + j) % 5][1];
        }

        // Transactions
        LocalDate newBusiness = BASE_DATE.plusDays(n % 1460);
        int term = 1;
        LocalDate periodStart = newBusiness;
        double premium = 300.0 + (n % 50) * 10 + vehicleCount * 100;
        double previousPremium = 0.0;
        LocalDate txnDate = newBusiness;

        for (int k = 1; k <= transactions; k++) {
            String kind = PATTERN[k - 1];
            String txnType;
            String reason;
            if (k == 1) {
                txnType = isFirstPc ? "Policy Change" : family[0];
                reason = "New business";
                txnDate = newBusiness;
            } else if (kind.equals("RN")) {
                term = term + 1;
                periodStart = yearLater(periodStart);
                txnDate = periodStart;
                txnType = family[2];
                reason = "Renewal";
                premium = premium * 1.05;
            } else {
                LocalDate next = txnDate.plusDays(60 + (n + k) % 60);
                LocalDate latest = periodStart.plusDays(360);
                txnDate = next.isAfter(latest) ? latest : next;
                txnType = family[1];
                reason = PC_REASONS[(n + k) % PC_REASONS.length];
                premium = premium + ((n + k) % 7 - 3) * 10;
            }
            if (isRewrite && k == 2) {
                txnType = "Rewrite";
            }
            LocalDate periodEnd = yearLater(periodStart);
            long historyId = 1_000_000L + (long) (n - 1) * 10 + k;

            ph.write(policyNo + "," + historyId + "," + txnType + "," + term + "," + txnDate.format(YMD) + ","
                    + periodStart.format(YMD) + "," + periodEnd.format(YMD) + "," + producer + ",PA," + reason + ","
                    + money(premium) + "," + money(premium - previousPremium) + "\n");
            previousPremium = premium;
            histories++;

            // Vehicles and their coverages in this transaction
            for (int j = 1; j <= vehicleCount; j++) {
                long vehId = vehIds[j - 1];
                vf.write(policyNo + "," + historyId + "," + vehId + "," + vins[j - 1] + "," + years[j - 1] + ","
                        + makes[j - 1] + "," + models[j - 1] + "\n");
                vehicleRows++;

                String biPremium = (isBadPremium && k == transactions) ? "N/A" : money(50 + (n + j) % 20);
                String compCode = isGap ? "GAP" : "COMP";
                long baseId = (long) n * 100 + j * 10;
                cf.write(policyNo + "," + historyId + "," + (baseId + 1) + "," + vehId + ",BI,100000,," + biPremium + "\n");
                cf.write(policyNo + "," + historyId + "," + (baseId + 2) + "," + vehId + ",PD,50000,," + money(35 + (n + j) % 10) + "\n");
                cf.write(policyNo + "," + historyId + "," + (baseId + 3) + "," + vehId + ",COLL,," + ((n + j) % 2 == 1 ? 500 : 1000) + ","
                        + money(90 + (n + j) % 40) + "\n");
                cf.write(policyNo + "," + historyId + "," + (baseId + 4) + "," + vehId + "," + compCode + ",,250," + money(60 + (n + j) % 15) + "\n");
                coverageRows += 4;
            }
            // Policy-level coverages (no vehicle)
            cf.write(policyNo + "," + historyId + "," + ((long) n * 100 + 95) + ",,UM,50000,," + money(30 + n % 10) + "\n");
            cf.write(policyNo + "," + historyId + "," + ((long) n * 100 + 96) + ",,MEDPAY," + (n % 2 == 1 ? 5000 : 10000) + ",,"
                    + money(25 + n % 10) + "\n");
            coverageRows += 2;
        }
    }

    /** One year later; day capped at 28 so every month is valid. */
    static LocalDate yearLater(LocalDate d) {
        return LocalDate.of(d.getYear() + 1, d.getMonthValue(), Math.min(d.getDayOfMonth(), 28));
    }

    /**
     * Amount with 2 decimals and a dot, whatever the computer's language settings.
     * Rounds the exact value half-to-even, so the output matches the existing flatten_big files to the cent.
     */
    static String money(double amount) {
        return new BigDecimal(amount).setScale(2, RoundingMode.HALF_EVEN).toPlainString();
    }

    static BufferedWriter writer(Path file) throws IOException {
        return Files.newBufferedWriter(file, StandardCharsets.UTF_8);
    }

    static void writeProducers(Path file) throws IOException {
        BufferedWriter w = writer(file);
        try {
            w.write("producer_cd,producer_nm,active_flg\n");
            for (int i = 1; i <= 20; i++) {
                w.write(String.format("P%03d,Agency %d,Y%n", i, i).replace(System.lineSeparator(), "\n"));
            }
        } finally {
            w.close();
        }
    }

    static void writeCoverageTypes(Path file) throws IOException {
        BufferedWriter w = writer(file);
        try {
            w.write("cov_cd,cov_desc,cov_level\n");
            w.write("BI,Bodily Injury,VEH\n");
            w.write("COLL,Collision,VEH\n");
            w.write("COMP,Comprehensive,VEH\n");
            w.write("MEDPAY,Medical Payments,POL\n");
            w.write("PD,Property Damage,VEH\n");
            w.write("UM,Uninsured Motorist,POL\n");
        } finally {
            w.close();
        }
    }
}
