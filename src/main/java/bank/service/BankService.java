package bank.service;

import bank.model.Account;
import bank.model.Money;
import bank.model.Transaction;
import bank.repository.BankRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** The bank rules (validations, transfers...). The SQL lives in the repository. */
public class BankService {

    /**
     * How much can leave an account in one day, adding withdrawals and transfers out.
     * Banks do this so a stolen card or password can't empty the account at once.
     */
    public static final BigDecimal DAILY_LIMIT = new BigDecimal("5000.00");

    private final BankRepository repo;

    public BankService(BankRepository repo) {
        this.repo = repo;
    }

    public Account openAccount(String holder, String cpf, Account.AccountType type, BigDecimal deposit) {
        String name = tidyName(holder);
        String cleanCpf = Cpf.clean(cpf);
        if (!Cpf.isValid(cleanCpf)) {
            throw new IllegalArgumentException("Invalid CPF");
        }
        if (deposit == null || deposit.signum() < 0) {
            throw new IllegalArgumentException("Initial deposit can't be negative");
        }

        if (repo.findByCpf(cleanCpf).isPresent()) {
            throw new IllegalStateException("There's already an account with this CPF");
        }

        Account account = new Account(name, cleanCpf, type, deposit);

        return repo.inTransaction(() -> {
            repo.saveAccount(account);

            if (deposit.signum() > 0) {
                repo.saveTransaction(new Transaction(
                    account.getId(), null,
                    Transaction.TransactionType.DEPOSIT,
                    deposit, account.getBalance(), "Initial deposit when opening the account"
                ));
            }
            return account;
        });
    }

    public Account deposit(String accountId, BigDecimal amount, String description) {
        Account account = findOrThrow(accountId);
        account.deposit(amount);

        return repo.inTransaction(() -> {
            repo.updateAccount(account);
            repo.saveTransaction(new Transaction(
                account.getId(), null,
                Transaction.TransactionType.DEPOSIT,
                amount, account.getBalance(),
                description != null ? description : "Deposit"
            ));
            return account;
        });
    }

    public Account withdraw(String accountId, BigDecimal amount, String description) {
        Account account = findOrThrow(accountId);
        checkDailyLimit(account, amount);
        account.withdraw(amount);

        return repo.inTransaction(() -> {
            repo.updateAccount(account);
            repo.saveTransaction(new Transaction(
                account.getId(), null,
                Transaction.TransactionType.WITHDRAWAL,
                amount, account.getBalance(),
                description != null ? description : "Withdrawal"
            ));
            return account;
        });
    }

    /** Both accounts and both statement lines are saved together, in a single transaction. */
    public void transfer(String sourceId, String targetId, BigDecimal amount) {
        transfer(sourceId, targetId, amount, null);
    }

    /** With a note ("rent", "pizza") that goes on both statement lines. */
    public void transfer(String sourceId, String targetId, BigDecimal amount, String note) {
        payAll(sourceId, List.of(new Payment(targetId, amount)), note);
    }

    /** One person in a list to pay, and how much they get. */
    public record Payment(String targetId, BigDecimal amount) {}

    /**
     * Pays several people from one account, all of them or nobody: with one closed account in
     * the list or not enough money for the last one, nothing moves, so there's no working out
     * later who got paid and who didn't. Each payment is a normal transfer on the statements,
     * and together they count toward the daily limit.
     */
    public void payAll(String sourceId, List<Payment> payments, String note) {
        if (payments.isEmpty()) {
            throw new IllegalArgumentException("There's nobody to pay");
        }
        String suffix = note == null || note.isBlank() ? "" : " - " + note.trim().replaceAll("\\s+", " ");
        if (suffix.length() > 63) {
            throw new IllegalArgumentException("The note can have at most 60 characters");
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Payment p : payments) {
            if (sourceId.equals(p.targetId())) {
                throw new IllegalArgumentException("Source and target accounts can't be the same");
            }
            if (!seen.add(p.targetId())) {
                throw new IllegalArgumentException("Account " + p.targetId() + " is in the list twice");
            }
            if (p.amount() != null) total = total.add(p.amount());  // Account.withdraw refuses a missing one
        }

        Account source = findOrThrow(sourceId);
        checkDailyLimit(source, total);
        // checked on the total: going one by one, the error would show the balance left halfway
        if (source.isActive() && total.compareTo(source.getBalance()) > 0) {
            throw new IllegalStateException("Insufficient funds. Current balance: " + Money.format(source.getBalance()));
        }

        repo.inTransaction(() -> {
            for (Payment p : payments) {
                BigDecimal amount = p.amount();
                Account target = findOrThrow(p.targetId());
                if (!target.isActive()) {
                    throw new IllegalStateException("Target account is closed"
                        + (payments.size() > 1 ? ": " + target.getHolder() : ""));
                }
                source.withdraw(amount);
                target.deposit(amount);
                repo.updateAccount(source);
                repo.updateAccount(target);

                repo.saveTransaction(new Transaction(
                    source.getId(), target.getId(),
                    Transaction.TransactionType.TRANSFER_OUT,
                    amount, source.getBalance(),
                    "Transfer to " + target.getId() + " (" + target.getHolder() + ")" + suffix
                ));
                repo.saveTransaction(new Transaction(
                    target.getId(), source.getId(),
                    Transaction.TransactionType.TRANSFER_IN,
                    amount, target.getBalance(),
                    "Transfer from " + source.getId() + " (" + source.getHolder() + ")" + suffix
                ));
            }
            return null;
        });
    }

    // goes in the description of a return, so the next one knows what was already sent back
    private static final String RETURN_NOTE = "return of ";

    /** A transfer that came in, and how much of it can still go back. */
    public record Returnable(Transaction received, BigDecimal left) {}

    /**
     * The transfers this account got and hasn't fully returned, newest first. Returns
     * themselves are left out: sending a refund back again is just a new transfer.
     */
    public List<Returnable> returnable(String accountId, int limit) {
        List<Transaction> statement = getStatement(accountId);
        return statement.stream()
            .filter(t -> t.getType() == Transaction.TransactionType.TRANSFER_IN && t.getOtherAccountId() != null)
            .filter(t -> !t.getDescription().contains(" - " + RETURN_NOTE + "TXN-"))
            .map(t -> new Returnable(t, t.getAmount().subtract(alreadyReturned(statement, t))))
            .filter(r -> r.left().signum() > 0)
            .filter(r -> findById(r.received().getOtherAccountId()).filter(Account::isActive).isPresent())
            .limit(limit)
            .toList();
    }

    private static BigDecimal alreadyReturned(List<Transaction> statement, Transaction received) {
        return statement.stream()
            .filter(t -> t.getType() == Transaction.TransactionType.TRANSFER_OUT)
            .filter(t -> received.getOtherAccountId().equals(t.getOtherAccountId()))
            .filter(t -> t.getDescription().endsWith(" - " + RETURN_NOTE + received.getId()))
            .map(Transaction::getAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * Sends a received transfer back to whoever sent it, all of it or a part. Never more than
     * what came in, counting earlier returns, and the other account comes from the transfer
     * itself, so there's no ID to type wrong. On the statements it's a normal transfer.
     */
    public void returnTransfer(String accountId, String transactionId, BigDecimal amount) {
        List<Transaction> statement = getStatement(accountId);
        Transaction received = statement.stream()
            .filter(t -> t.getId().equals(transactionId) && t.getType() == Transaction.TransactionType.TRANSFER_IN)
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("This account didn't receive that transfer"));
        BigDecimal left = received.getAmount().subtract(alreadyReturned(statement, received));
        if (amount != null && amount.compareTo(left) > 0) {
            throw new IllegalStateException(left.signum() == 0
                ? "This transfer was already returned"
                : "Only " + Money.format(left) + " of this transfer can still be returned");
        }
        transfer(accountId, received.getOtherAccountId(), amount, RETURN_NOTE + received.getId());
    }

    /**
     * Fixes the holder's name: a typo when the account was opened, or a name that changed
     * (after a marriage, for example). The same rules as when opening. Statement lines
     * already written keep the name they had, like a printed statement would.
     */
    public Account renameHolder(String accountId, String newName) {
        Account account = findOrThrow(accountId);
        if (!account.isActive()) {
            throw new IllegalStateException("This account is closed");
        }
        String name = tidyName(newName);
        if (name.equals(account.getHolder())) {
            throw new IllegalArgumentException("That's already the name on the account");
        }
        repo.updateHolder(accountId, name);
        return findOrThrow(accountId);
    }

    // "maria  silva " typed in a hurry is saved as "maria silva", so the list and the
    // statement don't show odd gaps
    private static String tidyName(String holder) {
        if (holder == null || holder.isBlank()) {
            throw new IllegalArgumentException("Account holder name is required");
        }
        String name = holder.trim().replaceAll("\\s+", " ");
        if (name.length() > 100) {
            throw new IllegalArgumentException("Account holder name can have at most 100 characters");
        }
        return name;
    }

    public Account closeAccount(String accountId) {
        Account account = findOrThrow(accountId);
        account.close();
        repo.updateAccount(account);
        return account;
    }

    /**
     * Moves whatever is left to another account and then closes this one, instead of making
     * people withdraw it by hand first. The move is a normal transfer, so it shows on both
     * statements and counts toward the daily limit.
     */
    public Account closeAccount(String accountId, String moveBalanceTo) {
        Account account = findOrThrow(accountId);
        if (account.getBalance().signum() > 0) {
            transfer(accountId, moveBalanceTo, account.getBalance(), "account closed");
        }
        return closeAccount(accountId);
    }

    public List<Transaction> getStatement(String accountId) {
        findOrThrow(accountId);
        return repo.listStatement(accountId);
    }

    /**
     * The accounts this one sent money to lately, most recent first and each once, so the
     * transfer screen can offer them instead of asking for the ID again. Closed ones are left
     * out, since a transfer to them would fail anyway.
     */
    public List<Account> recentTargets(String accountId, int limit) {
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        for (Transaction t : getStatement(accountId)) {
            if (t.getType() == Transaction.TransactionType.TRANSFER_OUT && t.getOtherAccountId() != null) {
                ids.add(t.getOtherAccountId());
            }
        }
        return ids.stream()
            .map(this::findById)
            .flatMap(Optional::stream)
            .filter(Account::isActive)
            .limit(limit)
            .toList();
    }

    /**
     * The last transfer of this same amount to this same account today, if there was one.
     * Paying the same thing twice is easy (the first one looked like it didn't go through),
     * and getting it back depends on the other person.
     */
    public Optional<Transaction> sameTransferToday(String sourceId, String targetId, BigDecimal amount) {
        // the statement comes newest first
        return since(getStatement(sourceId), LocalDate.now().atStartOfDay()).stream()
            .filter(t -> t.getType() == Transaction.TransactionType.TRANSFER_OUT)
            .filter(t -> targetId.equals(t.getOtherAccountId()) && t.getAmount().compareTo(amount) == 0)
            .findFirst();
    }

    /** Only the lines from `from` on, for "the last N days" in the menu. */
    public static List<Transaction> since(List<Transaction> statement, LocalDateTime from) {
        return statement.stream().filter(t -> !t.getCreatedAt().isBefore(from)).toList();
    }

    /**
     * Only the lines whose description has this text, ignoring case and accents, so
     * "aluguel" finds "Aluguel de outubro" and "agua" finds "Conta de água".
     */
    public static List<Transaction> matching(List<Transaction> statement, String text) {
        String wanted = folded(text);
        if (wanted.isEmpty()) return statement;
        return statement.stream()
            .filter(t -> t.getDescription() != null && folded(t.getDescription()).contains(wanted))
            .toList();
    }

    private static String folded(String text) {
        return java.text.Normalizer.normalize(text == null ? "" : text.trim(), java.text.Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "")
            .toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * The statement as CSV, oldest first, to open in a spreadsheet. Plain numbers with a dot
     * (no $ or thousands comma), so the spreadsheet can add them up. Money out is negative.
     */
    // fixed format: LocalDateTime.toString() drops the seconds when they're :00
    private static final java.time.format.DateTimeFormatter CSV_DATE =
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public static String statementCsv(List<Transaction> statement) {
        StringBuilder csv = new StringBuilder("date,type,amount,balance,description\n");
        List<Transaction> oldestFirst = statement.stream()
            .sorted(java.util.Comparator.comparing(Transaction::getCreatedAt))
            .toList();
        for (Transaction t : oldestFirst) {
            BigDecimal amount = t.isCredit() ? t.getAmount() : t.getAmount().negate();
            csv.append(t.getCreatedAt().format(CSV_DATE)).append(',')
               .append(t.getType().name().toLowerCase(java.util.Locale.ROOT)).append(',')
               .append(amount.toPlainString()).append(',')
               .append(t.getBalanceAfter().toPlainString()).append(',')
               .append(csvText(t.getDescription())).append('\n');
        }
        return csv.toString();
    }

    // quotes only when needed; a description can have a comma ("Rent, October")
    private static String csvText(String text) {
        if (text == null) return "";
        if (text.contains(",") || text.contains("\"") || text.contains("\n")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    public record Totals(BigDecimal moneyIn, BigDecimal moneyOut) {}

    /** What came in and what went out, for the bottom of the statement. */
    public static Totals totals(List<Transaction> statement) {
        BigDecimal in = BigDecimal.ZERO;
        BigDecimal out = BigDecimal.ZERO;
        for (Transaction t : statement) {
            if (t.isCredit()) {
                in = in.add(t.getAmount());
            } else {
                out = out.add(t.getAmount());
            }
        }
        return new Totals(in, out);
    }

    public record Month(java.time.YearMonth month, BigDecimal moneyIn, BigDecimal moneyOut) {
        public BigDecimal net() {
            return moneyIn.subtract(moneyOut);
        }
    }

    /**
     * The same totals split by month, newest first, to see which month the money went. Months
     * without any line are left out instead of showing as zero.
     */
    public static List<Month> byMonth(List<Transaction> statement) {
        java.util.Map<java.time.YearMonth, List<Transaction>> months = new java.util.TreeMap<>(java.util.Comparator.reverseOrder());
        for (Transaction t : statement) {
            months.computeIfAbsent(java.time.YearMonth.from(t.getCreatedAt()), m -> new java.util.ArrayList<>()).add(t);
        }
        return months.entrySet().stream()
            .map(e -> {
                Totals totals = totals(e.getValue());
                return new Month(e.getKey(), totals.moneyIn(), totals.moneyOut());
            })
            .toList();
    }

    /**
     * What the account had at the end of that day: the balance after its last line up to
     * then. "How much did I have on the 1st?" is the question when a bill comes back or the
     * month doesn't add up. Empty when the account had no line yet by that day.
     */
    public static Optional<BigDecimal> balanceOn(List<Transaction> statement, java.time.LocalDate day) {
        LocalDateTime end = day.plusDays(1).atStartOfDay();
        return statement.stream()
            .filter(t -> t.getCreatedAt().isBefore(end))
            .max(java.util.Comparator.comparing(Transaction::getCreatedAt))
            .map(Transaction::getBalanceAfter);
    }

    private static final java.time.format.DateTimeFormatter BR_DATE =
        java.time.format.DateTimeFormatter.ofPattern("d/M/uuuu").withResolverStyle(java.time.format.ResolverStyle.STRICT);

    /** "2026-12-01" or the Brazilian "1/12/2026"; empty for anything else, 31/02 included. */
    public static Optional<java.time.LocalDate> parseDay(String text) {
        String day = text == null ? "" : text.trim();
        try {
            return Optional.of(day.contains("/") ? java.time.LocalDate.parse(day, BR_DATE) : java.time.LocalDate.parse(day));
        } catch (java.time.format.DateTimeParseException e) {
            return Optional.empty();
        }
    }

    public record Recipient(String accountId, BigDecimal total, int count) {}

    /**
     * Where the transfers in the statement went, the most money first: the "where does it all
     * go" question the totals don't answer. Only transfers out, since deposits and
     * withdrawals have no other account. A tie in money goes to the one sent more often.
     */
    public static List<Recipient> topRecipients(List<Transaction> statement, int limit) {
        java.util.Map<String, Recipient> byAccount = new java.util.LinkedHashMap<>();
        for (Transaction t : statement) {
            if (t.getType() != Transaction.TransactionType.TRANSFER_OUT || t.getOtherAccountId() == null) continue;
            byAccount.merge(t.getOtherAccountId(), new Recipient(t.getOtherAccountId(), t.getAmount(), 1),
                (a, b) -> new Recipient(a.accountId(), a.total().add(b.total()), a.count() + b.count()));
        }
        return byAccount.values().stream()
            .sorted(java.util.Comparator.comparing(Recipient::total).thenComparingInt(Recipient::count).reversed())
            .limit(limit)
            .toList();
    }

    /** An open account and the day money last moved in it (or the day it was opened). */
    public record Quiet(Account account, LocalDateTime lastMove) {
        public long daysQuiet(LocalDate today) {
            return java.time.temporal.ChronoUnit.DAYS.between(lastMove.toLocalDate(), today);
        }
    }

    /**
     * Open accounts with no deposit, withdrawal or transfer since `cutoff`, the one quiet the
     * longest first. An account that never moved counts from the day it was opened, so a
     * new one isn't listed the day after. Banks call these dormant and check on them.
     */
    public List<Quiet> quietSince(LocalDateTime cutoff) {
        return listAccounts().stream()
            .filter(Account::isActive)
            .map(a -> {
                List<Transaction> statement = repo.listStatement(a.getId());
                // the statement comes newest first
                LocalDateTime last = statement.isEmpty() ? a.getCreatedAt() : statement.get(0).getCreatedAt();
                return new Quiet(a, last);
            })
            .filter(q -> q.lastMove().isBefore(cutoff))
            .sorted(java.util.Comparator.comparing(Quiet::lastMove))
            .toList();
    }

    public List<Account> listAccounts() {
        return repo.listAll();
    }

    public Optional<Account> findById(String id) {
        return repo.findById(id);
    }

    /** Nobody remembers an 8 character ID, so the menu also takes the CPF (with or without dots). */
    public Optional<Account> findByIdOrCpf(String text) {
        String clean = text.trim().toUpperCase();
        Optional<Account> byId = repo.findById(clean);
        if (byId.isPresent() || !Cpf.isValid(clean)) {
            return byId;
        }
        return repo.findByCpf(Cpf.clean(clean));
    }

    /**
     * Open accounts whose holder has the text in the name, ignoring accents and case, so
     * "joao" finds João. Two letters at least, or "a" would match half the bank.
     */
    public List<Account> findByName(String text) {
        String wanted = folded(text);
        if (wanted.length() < 2) return List.of();
        return repo.listAll().stream()
            .filter(Account::isActive)
            .filter(a -> folded(a.getHolder()).contains(wanted))
            .toList();
    }

    public BigDecimal totalBalance() {
        return listAccounts().stream()
            .filter(Account::isActive)
            .map(Account::getBalance)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** What can still leave the account today. */
    public BigDecimal availableToday(String accountId) {
        BigDecimal used = since(repo.listStatement(accountId), LocalDate.now().atStartOfDay()).stream()
            .filter(t -> !t.isCredit())
            .map(Transaction::getAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        return DAILY_LIMIT.subtract(used).max(BigDecimal.ZERO);
    }

    private void checkDailyLimit(Account account, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) return;  // Account.withdraw explains that one
        BigDecimal left = availableToday(account.getId());
        if (amount.compareTo(left) > 0) {
            throw new IllegalStateException("Daily limit of " + Money.format(DAILY_LIMIT)
                + " reached. Still available today: " + Money.format(left));
        }
    }

    private Account findOrThrow(String id) {
        return repo.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("Account not found: " + id));
    }

    public static String format(BigDecimal amount) {
        return Money.format(amount);
    }
}
