package bank;

import bank.model.Account;
import bank.model.Money;
import bank.model.Transaction;
import bank.repository.BankRepository;
import bank.service.BankService;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Scanner;

/** Terminal menu. */
public class Main {

    private static BankService service;
    private static final Scanner scanner = new Scanner(System.in);

    public static void main(String[] args) {
        // you can pass another file: java -jar banking-system.jar other.db
        String file = args.length > 0 ? args[0] : "bank.db";
        String url = "jdbc:sqlite:" + file;

        try (Connection conn = DriverManager.getConnection(url)) {
            System.out.println("Database connected: " + file);

            BankRepository repo = new BankRepository(conn);
            service = new BankService(repo);

            createSampleData();

            boolean running = true;
            while (running) {
                showMenu();
                String option = scanner.nextLine().trim();

                switch (option) {
                    case "1" -> openAccount();
                    case "2" -> makeDeposit();
                    case "3" -> makeWithdrawal();
                    case "4" -> makeTransfer();
                    case "5" -> showStatement();
                    case "6" -> listAccounts();
                    case "7" -> closeAccount();
                    case "8" -> showBalanceOn();
                    case "9" -> renameHolder();
                    case "10" -> showQuietAccounts();
                    case "11" -> paySeveral();
                    case "12" -> returnTransfer();
                    case "0" -> {
                        System.out.println("\nShutting down. Bye!");
                        running = false;
                    }
                    default -> System.out.println(Colors.red("Invalid option. Try again."));
                }
            }

        } catch (SQLException e) {
            System.err.println("Database error: " + e.getMessage());
        } catch (NoSuchElementException e) {
            // Ctrl+D / Ctrl+Z
            System.out.println("\nInput closed. Bye!");
        }
    }

    private static void showMenu() {
        System.out.println("\n=============================");
        System.out.println("   BANKING SYSTEM");
        System.out.println("=============================");
        System.out.println("1. Open new account");
        System.out.println("2. Deposit");
        System.out.println("3. Withdraw");
        System.out.println("4. Transfer");
        System.out.println("5. Statement");
        System.out.println("6. List accounts");
        System.out.println("7. Close account");
        System.out.println("8. Balance on a date");
        System.out.println("9. Fix the holder's name");
        System.out.println("10. Accounts with no movement");
        System.out.println("11. Pay several people at once");
        System.out.println("12. Return a transfer");
        System.out.println("0. Quit");
        System.out.print("\nChoose: ");
    }

    private static void openAccount() {
        System.out.println("\n--- OPEN ACCOUNT ---");
        System.out.print("Account holder name: ");
        String name = scanner.nextLine();
        System.out.print("CPF: ");
        String cpf = scanner.nextLine();
        // anything but 2 used to open a checking account without a word, a typo included
        Account.AccountType type = null;
        while (type == null) {
            System.out.print("Type (1-Checking / 2-Savings): ");
            type = Account.AccountType.parse(scanner.nextLine());
            if (type == null) System.out.println(Colors.red("Type 1 for checking or 2 for savings."));
        }
        System.out.print("Initial deposit (0 for none): $");
        BigDecimal deposit = readAmount();
        if (deposit == null) return;

        try {
            Account account = service.openAccount(name, cpf, type, deposit);
            System.out.println("\nAccount opened!");
            System.out.println("Your account ID: " + account.getId());
            System.out.println("Write this ID down, it's used in every operation.");
        } catch (RuntimeException e) {
            System.out.println(Colors.red("Error: " + e.getMessage()));
        }
    }

    private static void makeDeposit() {
        System.out.println("\n--- DEPOSIT ---");
        Account target = readAccount("Account (ID, CPF or name): ");
        if (target == null) return;
        String id = target.getId();
        System.out.print("Amount: $");
        BigDecimal amount = readAmount();
        if (amount == null) return;
        System.out.print("Description (Enter for default): ");
        String desc = scanner.nextLine().trim();

        try {
            Account account = service.deposit(id, amount, desc.isEmpty() ? null : desc);
            System.out.println("\nDeposit done! New balance: " + Money.format(account.getBalance()));
        } catch (RuntimeException e) {
            System.out.println(Colors.red("Error: " + e.getMessage()));
        }
    }

    private static void makeWithdrawal() {
        System.out.println("\n--- WITHDRAW ---");
        Account target = readAccount("Account (ID, CPF or name): ");
        if (target == null) return;
        String id = target.getId();
        System.out.print("Amount: $");
        BigDecimal amount = readAmount();
        if (amount == null) return;

        try {
            Account account = service.withdraw(id, amount, "ATM withdrawal");
            System.out.println("\nWithdrawal done! New balance: " + Money.format(account.getBalance()));
        } catch (RuntimeException e) {
            System.out.println(Colors.red("Error: " + e.getMessage()));
        }
    }

    private static void makeTransfer() {
        System.out.println("\n--- TRANSFER ---");
        Account source = readAccount("Source account (ID, CPF or name): ");
        if (source == null) return;
        // the people it sent money to lately get a number, like the contacts in a banking app
        List<Account> recent = service.recentTargets(source.getId(), 5);
        Account target;
        if (recent.isEmpty()) {
            target = readAccount("Target account (ID, CPF or name): ");
        } else {
            System.out.println("Sent to lately:");
            for (int i = 0; i < recent.size(); i++) {
                System.out.printf("  %d) %s  %s%n", i + 1, recent.get(i).getHolder(), recent.get(i).getId());
            }
            target = readAccount("Target account (ID, CPF or a number above): ", recent);
        }
        if (target == null) return;
        System.out.print("Amount: $");
        BigDecimal amount = readAmount();
        if (amount == null) return;
        System.out.print("Note for the statement, like \"rent\" (Enter for none): ");
        String note = scanner.nextLine();

        service.sameTransferToday(source.getId(), target.getId(), amount).ifPresent(t ->
            System.out.println(Colors.red(String.format("You already sent %s to %s today, at %tR. Is this another one?",
                Money.format(amount), target.getHolder(), t.getCreatedAt()))));
        // shows who's receiving it first, like banking apps do
        System.out.printf("Transfer %s from %s to %s? (y/N): ",
            Money.format(amount), source.getHolder(), target.getHolder());
        if (!scanner.nextLine().trim().equalsIgnoreCase("y")) {
            System.out.println("Cancelled.");
            return;
        }

        try {
            service.transfer(source.getId(), target.getId(), amount, note);
            System.out.println("\nTransfer done!");
        } catch (RuntimeException e) {
            System.out.println(Colors.red("Error: " + e.getMessage()));
        }
    }

    /** Salaries, or everyone's share of a trip: one list, one confirmation, all of it or nothing. */
    private static void paySeveral() {
        System.out.println("\n--- PAY SEVERAL PEOPLE ---");
        Account source = readAccount("Source account (ID, CPF or name): ");
        if (source == null) return;

        List<Account> people = new java.util.ArrayList<>();
        List<BankService.Payment> payments = new java.util.ArrayList<>();
        BigDecimal last = null;
        BigDecimal total = BigDecimal.ZERO;
        while (true) {
            System.out.print("Person " + (people.size() + 1) + " (ID, CPF or name, Enter to finish): ");
            String text = scanner.nextLine().trim();
            if (text.isEmpty()) break;
            // a wrong line only loses that line, not the people typed before it
            Account person = lookUp(text, List.of());
            if (person == null) continue;
            if (!person.isActive() || person.getId().equals(source.getId())
                || people.stream().anyMatch(p -> p.getId().equals(person.getId()))) {
                System.out.println(Colors.red(!person.isActive() ? "That account is closed."
                    : person.getId().equals(source.getId()) ? "That's the account paying."
                    : "Already in the list."));
                continue;
            }
            System.out.print(last == null ? "Amount: $" : "Amount (Enter for " + Money.format(last) + " again): $");
            String typed = scanner.nextLine();
            BigDecimal amount = null;
            try {
                amount = typed.isBlank() ? last : Money.parse(typed);
            } catch (NumberFormatException e) {
                // said below, together with a blank first amount and a zero
            }
            if (amount == null || amount.signum() <= 0) {
                System.out.println(Colors.red("Invalid amount: \"" + typed.trim() + "\". " + person.getHolder() + " wasn't added."));
                continue;
            }
            people.add(person);
            payments.add(new BankService.Payment(person.getId(), amount));
            total = total.add(amount);
            last = amount;
        }
        if (payments.isEmpty()) {
            System.out.println("Nobody in the list. Cancelled.");
            return;
        }
        System.out.print("Note for the statements, like \"salary\" (Enter for none): ");
        String note = scanner.nextLine();

        System.out.println();
        for (int i = 0; i < people.size(); i++) {
            System.out.printf("  %-24s %12s%n", people.get(i).getHolder(), Money.format(payments.get(i).amount()));
        }
        System.out.printf("Pay %s in total from %s? (y/N): ", Money.format(total), source.getHolder());
        if (!scanner.nextLine().trim().equalsIgnoreCase("y")) {
            System.out.println("Cancelled.");
            return;
        }
        try {
            service.payAll(source.getId(), payments, note);
            System.out.println("\nDone! " + people.size() + (people.size() == 1 ? " person" : " people") + " paid.");
        } catch (RuntimeException e) {
            System.out.println(Colors.red("Error: " + e.getMessage() + ". Nobody was paid."));
        }
    }

    /** The money came from the wrong person, or it was too much: back to whoever sent it. */
    private static void returnTransfer() {
        System.out.println("\n--- RETURN A TRANSFER ---");
        Account account = readAccount("Account that received it (ID, CPF or name): ");
        if (account == null) return;
        List<BankService.Returnable> received = service.returnable(account.getId(), 10);
        if (received.isEmpty()) {
            System.out.println("No transfer to return.");
            return;
        }
        System.out.println("Received lately:");
        for (int i = 0; i < received.size(); i++) {
            Transaction t = received.get(i).received();
            BigDecimal left = received.get(i).left();
            System.out.printf("  %d) %tF  %12s  %s%s%n", i + 1, t.getCreatedAt(), Money.format(t.getAmount()),
                t.getDescription(), left.compareTo(t.getAmount()) < 0 ? "  (" + Money.format(left) + " left to return)" : "");
        }
        System.out.print("Which one? (Enter to cancel): ");
        String typed = scanner.nextLine().trim();
        if (typed.isEmpty()) {
            System.out.println("Cancelled.");
            return;
        }
        BankService.Returnable chosen;
        try {
            chosen = received.get(Integer.parseInt(typed) - 1);
        } catch (NumberFormatException | IndexOutOfBoundsException e) {
            System.out.println(Colors.red("Type a number from 1 to " + received.size() + ". Cancelled."));
            return;
        }
        System.out.print("Amount (Enter for " + Money.format(chosen.left()) + "): $");
        String amountText = scanner.nextLine();
        BigDecimal amount;
        try {
            amount = amountText.isBlank() ? chosen.left() : Money.parse(amountText);
        } catch (NumberFormatException e) {
            System.out.println(Colors.red("Invalid amount: \"" + amountText.trim() + "\". Cancelled."));
            return;
        }
        String sender = service.findById(chosen.received().getOtherAccountId()).map(Account::getHolder).orElse("?");
        System.out.printf("Return %s to %s? (y/N): ", Money.format(amount), sender);
        if (!scanner.nextLine().trim().equalsIgnoreCase("y")) {
            System.out.println("Cancelled.");
            return;
        }
        try {
            service.returnTransfer(account.getId(), chosen.received().getId(), amount);
            System.out.println("\nReturned!");
        } catch (RuntimeException e) {
            System.out.println(Colors.red("Error: " + e.getMessage()));
        }
    }

    private static void showStatement() {
        System.out.println("\n--- STATEMENT ---");
        Account account = readAccount("Account (ID, CPF or name): ");
        if (account == null) return;

        try {
            List<Transaction> statement = service.getStatement(account.getId());
            System.out.print("Only the last N days? (Enter for everything): ");
            String days = scanner.nextLine().trim();
            if (!days.isEmpty()) {
                int n;
                try {
                    n = Integer.parseInt(days);
                } catch (NumberFormatException e) {
                    n = -1;
                }
                if (n < 1) {
                    System.out.println(Colors.red("Type a number of days, like 30. Cancelled."));
                    return;
                }
                statement = BankService.since(statement, java.time.LocalDate.now().minusDays(n - 1L).atStartOfDay());
            }
            // the notes on transfers made this worth it: how much went to "rent" this year?
            System.out.print("Only lines with this text, like \"rent\"? (Enter for all): ");
            statement = BankService.matching(statement, scanner.nextLine());

            List<String> lines = statement.stream().map(Transaction::toString).toList();
            // the line follows the longest row, since the descriptions vary in size
            int width = Math.max(60, lines.stream().mapToInt(String::length).max().orElse(0));
            String line = "-".repeat(width);

            System.out.println("\nStatement for account " + account.getId() + " (" + account.getHolder() + ")");
            System.out.println(line);
            if (lines.isEmpty()) {
                System.out.println("No transactions found.");
            } else {
                // the width above is measured on the plain lines; the colors go in after
                statement.forEach(t -> System.out.println(colored(t)));
            }
            System.out.println(line);
            if (!statement.isEmpty()) {
                BankService.Totals totals = BankService.totals(statement);
                System.out.println("Money in:  " + Colors.green(Money.format(totals.moneyIn())));
                System.out.println("Money out: " + Colors.red(Money.format(totals.moneyOut())));
                printMonths(BankService.byMonth(statement));
                printRecipients(BankService.topRecipients(statement, 3));
            }
            System.out.println("Current balance: " + Money.format(account.getBalance()));
            System.out.println("Can still take out today: " + Money.format(service.availableToday(account.getId())));
            if (!statement.isEmpty()) saveStatement(account, statement);
        } catch (RuntimeException e) {
            System.out.println(Colors.red("Error: " + e.getMessage()));
        }
    }

    /** Only when the statement covers more than one month; with one, it would repeat the totals above. */
    private static void printMonths(List<BankService.Month> months) {
        if (months.size() < 2) return;
        System.out.println("\nBy month:");
        for (BankService.Month m : months) {
            BigDecimal net = m.net();
            String sign = net.signum() < 0 ? "-" : "+";
            String netText = sign + Money.format(net.abs());
            System.out.printf("  %s   in %12s   out %12s   %s%n", m.month(),
                Money.format(m.moneyIn()), Money.format(m.moneyOut()),
                net.signum() < 0 ? Colors.red(netText) : Colors.green(netText));
        }
    }

    /** Who got the most of the transfers in the statement, by name, since the IDs say nothing. */
    private static void printRecipients(List<BankService.Recipient> recipients) {
        if (recipients.isEmpty()) return;
        System.out.println("\nTransfers went mostly to:");
        for (BankService.Recipient r : recipients) {
            String who = service.findById(r.accountId()).map(Account::getHolder).orElse("a closed account");
            System.out.printf("  %-24s %12s  (%d %s)%n", who, Money.format(r.total()), r.count(),
                r.count() == 1 ? "transfer" : "transfers");
        }
    }

    private static void saveStatement(Account account, List<Transaction> statement) {
        System.out.print("Save it as a CSV for a spreadsheet? (y/N): ");
        if (!scanner.nextLine().trim().equalsIgnoreCase("y")) return;
        java.nio.file.Path file = java.nio.file.Path.of("statement-" + account.getId() + ".csv");
        try {
            java.nio.file.Files.writeString(file, BankService.statementCsv(statement));
            System.out.println(Colors.green("Saved to " + file.toAbsolutePath()));
        } catch (java.io.IOException e) {
            System.out.println(Colors.red("Couldn't save the file: " + e.getMessage()));
        }
    }

    /** The statement line with the amount in green (money in) or red (money out). */
    static String colored(Transaction t) {
        String plain = t.toString();
        String amount = String.format("%s%12s", t.isCredit() ? "+" : "-", Money.format(t.getAmount()));
        String painted = t.isCredit() ? Colors.green(amount) : Colors.red(amount);
        return plain.replaceFirst(java.util.regex.Pattern.quote(amount), java.util.regex.Matcher.quoteReplacement(painted));
    }

    private static void listAccounts() {
        List<Account> accounts = service.listAccounts();
        System.out.println("\n--- ACCOUNTS ---");
        if (accounts.isEmpty()) {
            System.out.println("No accounts yet.");
        } else {
            accounts.forEach(a -> System.out.println("  " + a));
            System.out.println("\nTotal balance in active accounts: " + Money.format(service.totalBalance()));
        }
    }

    private static void showBalanceOn() {
        System.out.println("\n--- BALANCE ON A DATE ---");
        Account account = readAccount("Account (ID, CPF or name): ");
        if (account == null) return;
        System.out.print("Date (2026-12-01 or 01/12/2026): ");
        String text = scanner.nextLine();
        java.time.LocalDate day = BankService.parseDay(text).orElse(null);
        if (day == null) {
            System.out.println(Colors.red("Invalid date: \"" + text.trim() + "\". Cancelled."));
            return;
        }
        if (day.isAfter(java.time.LocalDate.now())) {
            System.out.println(Colors.red("That day hasn't come yet. Current balance: " + Money.format(account.getBalance())));
            return;
        }
        try {
            List<Transaction> statement = service.getStatement(account.getId());
            java.util.Optional<BigDecimal> balance = BankService.balanceOn(statement, day);
            if (balance.isEmpty()) {
                System.out.println("No movement in this account by " + day + ", so " + Money.format(BigDecimal.ZERO) + ".");
                return;
            }
            System.out.println("At the end of " + day + ": " + Money.format(balance.get()));
            BigDecimal change = account.getBalance().subtract(balance.get());
            if (change.signum() != 0) {
                String text2 = (change.signum() > 0 ? "+" : "-") + Money.format(change.abs()) + " since then";
                System.out.println("Now: " + Money.format(account.getBalance()) + " ("
                    + (change.signum() > 0 ? Colors.green(text2) : Colors.red(text2)) + ")");
            }
        } catch (RuntimeException e) {
            System.out.println(Colors.red("Error: " + e.getMessage()));
        }
    }

    private static void showQuietAccounts() {
        System.out.println("\n--- ACCOUNTS WITH NO MOVEMENT ---");
        System.out.print("For how many days? (Enter for 90): ");
        String text = scanner.nextLine().trim();
        int days;
        try {
            days = text.isEmpty() ? 90 : Integer.parseInt(text);
        } catch (NumberFormatException e) {
            days = -1;
        }
        if (days < 1 || days > 3650) {
            System.out.println(Colors.red("Type a number of days from 1 to 3650. Cancelled."));
            return;
        }
        java.time.LocalDate today = java.time.LocalDate.now();
        List<BankService.Quiet> quiet = service.quietSince(today.minusDays(days).atStartOfDay());
        if (quiet.isEmpty()) {
            System.out.println("Every open account had some movement in the last " + days + " days.");
            return;
        }
        BigDecimal parked = BigDecimal.ZERO;
        for (BankService.Quiet q : quiet) {
            Account a = q.account();
            parked = parked.add(a.getBalance());
            System.out.printf("  %s  %-20s %12s   last movement %s (%d days ago)%n",
                a.getId(), a.getHolder(), Money.format(a.getBalance()),
                q.lastMove().toLocalDate(), q.daysQuiet(today));
        }
        System.out.println("\n" + quiet.size() + (quiet.size() == 1 ? " account" : " accounts")
            + " holding " + Money.format(parked) + " in total.");
    }

    private static void renameHolder() {
        System.out.println("\n--- FIX THE HOLDER'S NAME ---");
        Account account = readAccount("Account (ID, CPF or name): ");
        if (account == null) return;
        System.out.print("New name (now \"" + account.getHolder() + "\", Enter keeps it): ");
        String name = scanner.nextLine();
        if (name.isBlank()) {
            System.out.println("Nothing changed.");
            return;
        }
        try {
            Account renamed = service.renameHolder(account.getId(), name);
            System.out.println("Done: " + account.getHolder() + " -> " + renamed.getHolder());
            System.out.println("Old statement lines keep the name they were written with.");
        } catch (RuntimeException e) {
            System.out.println(Colors.red("Error: " + e.getMessage()));
        }
    }

    private static void closeAccount() {
        System.out.println("\n--- CLOSE ACCOUNT ---");
        Account account = readAccount("Account (ID, CPF or name): ");
        if (account == null) return;
        // with money still in it, the closing used to stop at an error; now it asks where it goes
        Account target = null;
        if (account.getBalance().signum() > 0) {
            System.out.println("It still has " + Money.format(account.getBalance()) + ".");
            target = readAccount("Account to move it to (ID, CPF or name): ");
            if (target == null) return;
        }
        System.out.print("Close the account of " + account.getHolder()
            + (target == null ? "" : ", moving the balance to " + target.getHolder()) + "? (y/N): ");
        if (!scanner.nextLine().trim().equalsIgnoreCase("y")) {
            System.out.println("Cancelled.");
            return;
        }
        try {
            if (target == null) service.closeAccount(account.getId());
            else service.closeAccount(account.getId(), target.getId());
            System.out.println("Account closed.");
        } catch (RuntimeException e) {
            System.out.println(Colors.red("Error: " + e.getMessage()));
        }
    }

    private static void createSampleData() {
        if (!service.listAccounts().isEmpty()) return;

        System.out.println("Creating sample accounts...");
        // made up CPFs, but valid ones
        Account a1 = service.openAccount("Maria Silva", "529.982.247-25", Account.AccountType.CHECKING, new BigDecimal("1500.00"));
        Account a2 = service.openAccount("João Santos", "111.444.777-35", Account.AccountType.SAVINGS, new BigDecimal("800.00"));
        service.transfer(a1.getId(), a2.getId(), new BigDecimal("300.00"));
        System.out.println("Sample accounts created! IDs: " + a1.getId() + ", " + a2.getId());
    }

    /** Asks for the ID and checks right away that the account exists, before asking the rest. */
    private static Account readAccount(String prompt) {
        return readAccount(prompt, List.of());
    }

    /** Same, but "1", "2"... picks from the accounts listed just before. */
    private static Account readAccount(String prompt, List<Account> numbered) {
        System.out.print(prompt);
        return lookUp(scanner.nextLine().trim(), numbered);
    }

    private static Account lookUp(String id, List<Account> numbered) {
        Account account = null;
        if (id.matches("[1-9]") && Integer.parseInt(id) <= numbered.size()) {
            account = numbered.get(Integer.parseInt(id) - 1);
        } else {
            account = service.findByIdOrCpf(id).orElse(null);
        }
        if (account == null && id.matches(".*\\p{L}.*")) {
            account = pickByName(id);
        }
        if (account == null) {
            System.out.println(Colors.red("Account not found: " + id));
        } else {
            System.out.println("  " + account.getHolder() + (account.isActive() ? "" : " (closed)"));
        }
        return account;
    }

    /** Part of the holder's name: one match is the account, more than one asks which. */
    private static Account pickByName(String text) {
        List<Account> found = service.findByName(text);
        if (found.size() <= 1) return found.isEmpty() ? null : found.get(0);
        for (int i = 0; i < Math.min(found.size(), 9); i++) {
            Account a = found.get(i);
            System.out.println("  " + (i + 1) + ". " + a.getHolder() + "  " + a.getId());
        }
        System.out.print("Which one? ");
        String pick = scanner.nextLine().trim();
        if (pick.matches("[1-9]") && Integer.parseInt(pick) <= Math.min(found.size(), 9)) {
            return found.get(Integer.parseInt(pick) - 1);
        }
        return null;
    }

    /** Reads an amount. Returns null (and says so) if the text isn't a number. */
    private static BigDecimal readAmount() {
        String text = scanner.nextLine();
        try {
            return Money.parse(text);
        } catch (NumberFormatException e) {
            System.out.println(Colors.red("Invalid amount: \"" + text.trim() + "\". Cancelled."));
            return null;
        }
    }
}
