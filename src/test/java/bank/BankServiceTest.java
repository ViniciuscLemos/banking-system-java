package bank;

import bank.model.Account;
import bank.model.Transaction;
import bank.repository.BankRepository;
import bank.service.BankService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// service + repository using a real SQLite database
class BankServiceTest {

    // made up CPFs, but valid ones
    static final String CPF_MARIA = "52998224725";
    static final String CPF_JOAO = "11144477735";

    @TempDir
    Path folder;

    Connection conn;
    BankService service;

    @BeforeEach
    void open() throws SQLException {
        conn = connect();
        service = new BankService(new BankRepository(conn));
    }

    @AfterEach
    void close() throws SQLException {
        conn.close();
    }

    Connection connect() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("test.db"));
    }

    static BigDecimal money(String amount) {
        return new BigDecimal(amount);
    }

    @Test
    void opensAccountWithInitialDeposit() {
        Account account = service.openAccount("Maria", "529.982.247-25", Account.AccountType.CHECKING, money("100"));

        Account saved = service.findById(account.getId()).orElseThrow();
        assertEquals(account.getId(), saved.getId());
        assertEquals(CPF_MARIA, saved.getCpf());  // CPF saved without punctuation
        assertEquals(money("100.00"), saved.getBalance());
        assertEquals(1, service.getStatement(account.getId()).size());
    }

    @Test
    void validatesOpeningData() {
        assertThrows(IllegalArgumentException.class,
            () -> service.openAccount(" ", CPF_MARIA, Account.AccountType.CHECKING, money("0")));
        assertThrows(IllegalArgumentException.class,
            () -> service.openAccount("Maria", "12345678901", Account.AccountType.CHECKING, money("0")));
        assertThrows(IllegalArgumentException.class,
            () -> service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("-1")));

        service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("0"));
        assertThrows(IllegalStateException.class,
            () -> service.openAccount("Someone else", CPF_MARIA, Account.AccountType.CHECKING, money("0")));
    }

    @Test
    void depositAndWithdrawalPersistTheBalance() {
        Account account = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("100"));

        service.deposit(account.getId(), money("50.25"), null);
        service.withdraw(account.getId(), money("20.10"), null);

        assertEquals(money("130.15"), service.findById(account.getId()).orElseThrow().getBalance());
    }

    @Test
    void amountsAreExact() {
        // With double, 0.1 + 0.2 would be 0.30000000000000004
        Account account = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("0.10"));
        service.deposit(account.getId(), money("0.20"), null);
        assertEquals(money("0.30"), service.findById(account.getId()).orElseThrow().getBalance());
    }

    @Test
    void cantWithdrawMoreThanTheBalance() {
        Account account = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("10"));
        assertThrows(IllegalStateException.class, () -> service.withdraw(account.getId(), money("10.01"), null));
        assertThrows(IllegalArgumentException.class, () -> service.deposit(account.getId(), money("0"), null));
        assertEquals(money("10.00"), service.findById(account.getId()).orElseThrow().getBalance());
    }

    @Test
    void transferMovesBalanceAndAddsOneLinePerAccount() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("1500"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.SAVINGS, money("800"));

        service.transfer(maria.getId(), joao.getId(), money("300"));

        assertEquals(money("1200.00"), service.findById(maria.getId()).orElseThrow().getBalance());
        assertEquals(money("1100.00"), service.findById(joao.getId()).orElseThrow().getBalance());

        List<Transaction> mariaStatement = service.getStatement(maria.getId());
        assertEquals(2, mariaStatement.size());
        assertEquals(Transaction.TransactionType.TRANSFER_OUT, mariaStatement.get(0).getType());
        assertEquals(joao.getId(), mariaStatement.get(0).getOtherAccountId());

        List<Transaction> joaoStatement = service.getStatement(joao.getId());
        assertEquals(2, joaoStatement.size());
        assertEquals(Transaction.TransactionType.TRANSFER_IN, joaoStatement.get(0).getType());
    }

    @Test
    void transferNoteGoesOnBothStatements() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("1500"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.SAVINGS, money("0"));
        service.transfer(maria.getId(), joao.getId(), money("700"), "  rent   November ");
        assertTrue(service.getStatement(maria.getId()).stream()
            .anyMatch(t -> t.getDescription().endsWith("(João) - rent November")));
        assertTrue(service.getStatement(joao.getId()).stream()
            .anyMatch(t -> t.getDescription().endsWith("(Maria) - rent November")));
        assertThrows(IllegalArgumentException.class,
            () -> service.transfer(maria.getId(), joao.getId(), money("1"), "x".repeat(61)));
        assertEquals(money("800.00"), service.findById(maria.getId()).orElseThrow().getBalance());
    }

    @Test
    void invalidTransferChangesNothing() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("100"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.CHECKING, money("0"));

        assertThrows(IllegalStateException.class, () -> service.transfer(maria.getId(), joao.getId(), money("500")));
        assertThrows(IllegalArgumentException.class, () -> service.transfer(maria.getId(), maria.getId(), money("1")));
        assertThrows(IllegalArgumentException.class, () -> service.transfer(maria.getId(), "NOTEXIST", money("1")));

        assertEquals(money("100.00"), service.findById(maria.getId()).orElseThrow().getBalance());
        assertEquals(1, service.getStatement(maria.getId()).size());
    }

    @Test
    void paysSeveralPeopleAtOnceOrNobody() {
        Account shop = service.openAccount("Shop", "12345678909", Account.AccountType.CHECKING, money("6000"));
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("0"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.CHECKING, money("0"));

        service.payAll(shop.getId(), List.of(
            new BankService.Payment(maria.getId(), money("1200.50")),
            new BankService.Payment(joao.getId(), money("900"))), "salary");
        assertEquals(money("3899.50"), service.findById(shop.getId()).orElseThrow().getBalance());
        assertEquals(money("1200.50"), service.findById(maria.getId()).orElseThrow().getBalance());
        List<Transaction> lines = service.getStatement(shop.getId());
        assertEquals(3, lines.size());  // the opening deposit and one line per person
        // newest first, each with the balance right after it
        assertEquals(money("3899.50"), lines.get(0).getBalanceAfter());
        assertEquals(money("4799.50"), lines.get(1).getBalanceAfter());
        assertTrue(lines.get(0).getDescription().endsWith("(João) - salary"));

        // each fits the daily limit alone, together they don't
        List<BankService.Payment> tooMuch = List.of(
            new BankService.Payment(maria.getId(), money("1500")),
            new BankService.Payment(joao.getId(), money("1500")));
        assertThrows(IllegalStateException.class, () -> service.payAll(shop.getId(), tooMuch, null));
        // Maria could pay Joao, but not Joao and the shop
        IllegalStateException broke = assertThrows(IllegalStateException.class, () -> service.payAll(maria.getId(), List.of(
            new BankService.Payment(joao.getId(), money("1000")),
            new BankService.Payment(shop.getId(), money("1000"))), null));
        assertTrue(broke.getMessage().contains("$1,200.50"));
        assertThrows(IllegalArgumentException.class, () -> service.payAll(shop.getId(), List.of(
            new BankService.Payment(maria.getId(), money("1")),
            new BankService.Payment(maria.getId(), money("1"))), null));
        assertThrows(IllegalArgumentException.class, () -> service.payAll(shop.getId(), List.of(), null));

        // the last one in the list is closed: the first doesn't get paid either
        service.withdraw(joao.getId(), money("900"), null);
        service.closeAccount(joao.getId());
        IllegalStateException closed = assertThrows(IllegalStateException.class, () -> service.payAll(shop.getId(), List.of(
            new BankService.Payment(maria.getId(), money("10")),
            new BankService.Payment(joao.getId(), money("10"))), null));
        assertTrue(closed.getMessage().contains("João"));
        assertEquals(money("3899.50"), service.findById(shop.getId()).orElseThrow().getBalance());
        assertEquals(money("1200.50"), service.findById(maria.getId()).orElseThrow().getBalance());
        assertEquals(3, service.getStatement(shop.getId()).size());
        assertEquals(1, service.getStatement(maria.getId()).size());
    }

    @Test
    void closingMovesTheBalanceToAnotherAccount() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("250.40"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.SAVINGS, money("10"));
        service.closeAccount(maria.getId(), joao.getId());

        assertFalse(service.findById(maria.getId()).orElseThrow().isActive());
        assertEquals(0, money("260.40").compareTo(service.findById(joao.getId()).orElseThrow().getBalance()));
        assertTrue(service.getStatement(joao.getId()).stream().anyMatch(t -> t.getDescription().contains("account closed")));
        // to itself, nothing moves and the account stays open
        Account ana = service.openAccount("Ana", "390.533.447-05", Account.AccountType.CHECKING, money("5"));
        assertThrows(IllegalArgumentException.class, () -> service.closeAccount(ana.getId(), ana.getId()));
        assertTrue(service.findById(ana.getId()).orElseThrow().isActive());
    }

    @Test
    void closesAccountOnlyWithZeroBalance() {
        Account account = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("10"));
        assertThrows(IllegalStateException.class, () -> service.closeAccount(account.getId()));

        service.withdraw(account.getId(), money("10"), null);
        service.closeAccount(account.getId());

        assertFalse(service.findById(account.getId()).orElseThrow().isActive());
        assertThrows(IllegalStateException.class, () -> service.deposit(account.getId(), money("1"), null));
    }

    @Test
    void dataSurvivesReopeningTheProgram() throws SQLException {
        Account account = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("100"));
        service.deposit(account.getId(), money("1"), null);
        conn.close();

        // close and open again, as if it were another run of the program
        conn = connect();
        service = new BankService(new BankRepository(conn));

        service.deposit(account.getId(), money("2"), null);
        service.deposit(account.getId(), money("3"), null);

        Account reopened = service.findById(account.getId()).orElseThrow();
        assertEquals(money("106.00"), reopened.getBalance());
        assertEquals(account.getCreatedAt(), reopened.getCreatedAt());
        assertEquals(4, service.getStatement(account.getId()).size());
    }

    @Test
    void totalBalanceAddsActiveAccounts() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("10.50"));
        service.openAccount("João", CPF_JOAO, Account.AccountType.CHECKING, money("4.50"));
        assertEquals(money("15.00"), service.totalBalance());

        service.withdraw(maria.getId(), money("10.50"), null);
        service.closeAccount(maria.getId());
        assertEquals(money("4.50"), service.totalBalance());
    }

    @Test
    void statementTotals() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("100"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.CHECKING, money("0"));
        service.withdraw(maria.getId(), money("20"), null);
        service.transfer(maria.getId(), joao.getId(), money("30.50"));
        service.deposit(maria.getId(), money("5"), null);

        BankService.Totals totals = BankService.totals(service.getStatement(maria.getId()));
        assertEquals(money("105.00"), totals.moneyIn());
        assertEquals(money("50.50"), totals.moneyOut());
    }

    @Test
    void recentTargetsComeNewestFirstAndOnce() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("500"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.CHECKING, money("0"));
        Account ana = service.openAccount("Ana", "39053344705", Account.AccountType.CHECKING, money("0"));
        assertEquals(List.of(), service.recentTargets(maria.getId(), 5));

        service.transfer(maria.getId(), joao.getId(), money("10"));
        service.transfer(maria.getId(), ana.getId(), money("10"));
        service.transfer(maria.getId(), joao.getId(), money("10"));
        // money that came in doesn't count, only what was sent
        service.transfer(ana.getId(), maria.getId(), money("5"));

        assertEquals(List.of(joao.getId(), ana.getId()),
            service.recentTargets(maria.getId(), 5).stream().map(Account::getId).toList());
        assertEquals(1, service.recentTargets(maria.getId(), 1).size());

        // a closed account isn't offered anymore
        service.closeAccount(ana.getId(), maria.getId());
        assertEquals(List.of(joao.getId()),
            service.recentTargets(maria.getId(), 5).stream().map(Account::getId).toList());
    }

    @Test
    void noticesTheSameTransferTwiceInADay() throws SQLException {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("500"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.CHECKING, money("100"));
        assertTrue(service.sameTransferToday(maria.getId(), joao.getId(), money("50")).isEmpty());

        service.transfer(maria.getId(), joao.getId(), money("50"), "pizza");
        // 50 and 50.00 are the same money, and the note doesn't have to match
        assertTrue(service.sameTransferToday(maria.getId(), joao.getId(), money("50.00")).orElseThrow()
            .getDescription().endsWith("pizza"));
        // another amount or the other way around is a different transfer
        assertTrue(service.sameTransferToday(maria.getId(), joao.getId(), money("50.01")).isEmpty());
        assertTrue(service.sameTransferToday(joao.getId(), maria.getId(), money("50")).isEmpty());

        // yesterday's doesn't count
        try (java.sql.PreparedStatement ps = conn.prepareStatement("UPDATE transactions SET created_at = ?")) {
            ps.setString(1, java.time.LocalDateTime.now().minusDays(1).toString());
            ps.executeUpdate();
        }
        assertTrue(service.sameTransferToday(maria.getId(), joao.getId(), money("50")).isEmpty());
    }

    @Test
    void returnsAReceivedTransfer() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("500"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.CHECKING, money("100"));
        assertTrue(service.returnable(joao.getId(), 10).isEmpty());  // the opening deposit isn't a transfer

        service.transfer(maria.getId(), joao.getId(), money("80"), "rent");
        service.transfer(maria.getId(), joao.getId(), money("80"), "rent");
        List<BankService.Returnable> received = service.returnable(joao.getId(), 10);
        assertEquals(2, received.size());
        String second = received.get(0).received().getId();

        // part of it first: only the rest is left, and the other transfer isn't touched
        service.returnTransfer(joao.getId(), second, money("30"));
        received = service.returnable(joao.getId(), 10);
        assertEquals(List.of(money("50.00"), money("80.00")), received.stream().map(BankService.Returnable::left).toList());
        IllegalStateException tooMuch = assertThrows(IllegalStateException.class,
            () -> service.returnTransfer(joao.getId(), second, money("50.01")));
        assertTrue(tooMuch.getMessage().contains("$50.00"));

        service.returnTransfer(joao.getId(), second, money("50"));
        assertEquals(1, service.returnable(joao.getId(), 10).size());
        assertThrows(IllegalStateException.class, () -> service.returnTransfer(joao.getId(), second, money("1")));
        assertEquals(money("420.00"), service.findById(maria.getId()).orElseThrow().getBalance());
        assertEquals(money("180.00"), service.findById(joao.getId()).orElseThrow().getBalance());

        // what Maria got back is not offered for returning again, and it was never hers to return
        assertTrue(service.returnable(maria.getId(), 10).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.returnTransfer(maria.getId(), second, money("1")));
        assertThrows(IllegalArgumentException.class,
            () -> service.returnTransfer(joao.getId(), service.returnable(joao.getId(), 1).get(0).received().getId(), money("0")));
    }

    @Test
    void cantReturnToAClosedAccount() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("80"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.CHECKING, money("0"));
        service.transfer(maria.getId(), joao.getId(), money("80"));
        String received = service.returnable(joao.getId(), 10).get(0).received().getId();
        service.closeAccount(maria.getId());

        assertTrue(service.returnable(joao.getId(), 10).isEmpty());
        assertThrows(IllegalStateException.class, () -> service.returnTransfer(joao.getId(), received, money("80")));
        assertEquals(money("80.00"), service.findById(joao.getId()).orElseThrow().getBalance());
    }

    @Test
    void holderNameIsTidiedUp() {
        Account maria = service.openAccount("  Maria \t  da   Silva ", CPF_MARIA, Account.AccountType.CHECKING, money("0"));
        assertEquals("Maria da Silva", maria.getHolder());
        assertThrows(IllegalArgumentException.class,
            () -> service.openAccount("x".repeat(101), CPF_JOAO, Account.AccountType.CHECKING, money("0")));
    }

    @Test
    void holderNameCanBeFixedLater() {
        Account maria = service.openAccount("Maria Slva", CPF_MARIA, Account.AccountType.CHECKING, money("100"));
        Account renamed = service.renameHolder(maria.getId(), "  Maria   Silva Souza ");
        assertEquals("Maria Silva Souza", renamed.getHolder());
        assertEquals("Maria Silva Souza", service.findById(maria.getId()).orElseThrow().getHolder());
        // the money and the CPF stay as they were, and the new name is found by search
        assertEquals(0, money("100").compareTo(renamed.getBalance()));
        assertEquals(CPF_MARIA, renamed.getCpf());
        assertEquals(List.of(maria.getId()), service.findByName("souza").stream().map(Account::getId).toList());

        assertThrows(IllegalArgumentException.class, () -> service.renameHolder(maria.getId(), "   "));
        assertThrows(IllegalArgumentException.class, () -> service.renameHolder(maria.getId(), "x".repeat(101)));
        assertThrows(IllegalArgumentException.class, () -> service.renameHolder(maria.getId(), "Maria Silva Souza"));
        assertThrows(IllegalArgumentException.class, () -> service.renameHolder("NOPE1234", "Someone"));

        Account joao = service.openAccount("Joao", CPF_JOAO, Account.AccountType.CHECKING, money("0"));
        service.closeAccount(joao.getId());
        assertThrows(IllegalStateException.class, () -> service.renameHolder(joao.getId(), "João Souza"));
    }

    @Test
    void statementAsCsv() {
        java.time.LocalDateTime day = java.time.LocalDateTime.of(2026, 11, 10, 9, 30, 15, 123_000_000);
        List<Transaction> statement = List.of(
            new Transaction("2", "A", null, Transaction.TransactionType.WITHDRAWAL, money("1200"), money("300"), "Rent, November", day.plusDays(1)),
            new Transaction("1", "A", null, Transaction.TransactionType.DEPOSIT, money("1500"), money("1500"), "Salary", day)
        );
        assertEquals(
            "date,type,amount,balance,description\n"
            + "2026-11-10 09:30:15,deposit,1500.00,1500.00,Salary\n"
            + "2026-11-11 09:30:15,withdrawal,-1200.00,300.00,\"Rent, November\"\n",
            BankService.statementCsv(statement));
    }

    @Test
    void statementLinesWithAText() {
        java.time.LocalDateTime now = java.time.LocalDateTime.of(2026, 11, 28, 9, 0);
        List<Transaction> statement = List.of(
            new Transaction("1", "A", null, Transaction.TransactionType.WITHDRAWAL, money("1200"), money("300"), "Aluguel de outubro", now),
            new Transaction("2", "A", null, Transaction.TransactionType.WITHDRAWAL, money("80"), money("220"), "Conta de água", now),
            new Transaction("3", "A", null, Transaction.TransactionType.DEPOSIT, money("10"), money("230"), null, now)
        );
        assertEquals(List.of("Aluguel de outubro"), BankService.matching(statement, " ALUGUEL ").stream().map(Transaction::getDescription).toList());
        assertEquals(List.of("Conta de água"), BankService.matching(statement, "agua").stream().map(Transaction::getDescription).toList());
        assertEquals(3, BankService.matching(statement, "").size());
        assertTrue(BankService.matching(statement, "pix").isEmpty());
    }

    @Test
    void statementSinceADay() {
        java.time.LocalDateTime now = java.time.LocalDateTime.of(2026, 10, 30, 12, 0);
        List<Transaction> statement = List.of(
            new Transaction("1", "A", null, Transaction.TransactionType.DEPOSIT, money("10"), money("10"), "new", now),
            new Transaction("2", "A", null, Transaction.TransactionType.DEPOSIT, money("5"), money("5"), "old", now.minusDays(40))
        );
        List<Transaction> recent = BankService.since(statement, now.minusDays(30));
        assertEquals(1, recent.size());
        assertEquals("new", recent.get(0).getDescription());
        assertEquals(2, BankService.since(statement, now.minusDays(40)).size());
    }

    @Test
    void whereTheTransfersWent() {
        java.time.LocalDateTime day = java.time.LocalDateTime.of(2026, 12, 1, 9, 0);
        List<Transaction> statement = List.of(
            new Transaction("1", "A", "B", Transaction.TransactionType.TRANSFER_OUT, money("50"), money("950"), "lunch", day),
            new Transaction("2", "A", "C", Transaction.TransactionType.TRANSFER_OUT, money("1200"), money("-250"), "rent", day),
            new Transaction("3", "A", "B", Transaction.TransactionType.TRANSFER_OUT, money("30"), money("920"), "uber", day),
            new Transaction("4", "A", "D", Transaction.TransactionType.TRANSFER_IN, money("5000"), money("5000"), "salary", day),
            new Transaction("5", "A", null, Transaction.TransactionType.WITHDRAWAL, money("300"), money("620"), "cash", day),
            new Transaction("6", "A", "E", Transaction.TransactionType.TRANSFER_OUT, money("80"), money("540"), "gift", day)
        );
        List<BankService.Recipient> top = BankService.topRecipients(statement, 3);
        // money in and cash out don't count; B and E tie at 80, B was sent twice
        assertEquals(List.of("C", "B", "E"), top.stream().map(BankService.Recipient::accountId).toList());
        assertEquals(money("80.00"), top.get(1).total());
        assertEquals(2, top.get(1).count());
        assertEquals(1, BankService.topRecipients(statement, 1).size());
        assertTrue(BankService.topRecipients(statement.subList(3, 5), 3).isEmpty());
    }

    @Test
    void balanceAtTheEndOfADay() {
        java.time.LocalDateTime nov = java.time.LocalDateTime.of(2026, 11, 20, 9, 0);
        List<Transaction> statement = List.of(
            new Transaction("1", "A", null, Transaction.TransactionType.DEPOSIT, money("100"), money("100"), "pay", nov),
            new Transaction("2", "A", "B", Transaction.TransactionType.TRANSFER_OUT, money("30"), money("70"), "rent", nov.plusHours(5)),
            new Transaction("3", "A", null, Transaction.TransactionType.WITHDRAWAL, money("20"), money("50"), "cash", nov.plusDays(3))
        );
        // the last line of the day counts, and a quiet day keeps the one before it
        assertEquals(money("70.00"), BankService.balanceOn(statement, java.time.LocalDate.of(2026, 11, 20)).orElseThrow());
        assertEquals(money("70.00"), BankService.balanceOn(statement, java.time.LocalDate.of(2026, 11, 22)).orElseThrow());
        assertEquals(money("50.00"), BankService.balanceOn(statement, java.time.LocalDate.of(2026, 12, 31)).orElseThrow());
        assertTrue(BankService.balanceOn(statement, java.time.LocalDate.of(2026, 11, 19)).isEmpty());
        // newest first, the way the statement comes from the database, gives the same
        assertEquals(money("70.00"), BankService.balanceOn(List.of(statement.get(2), statement.get(1), statement.get(0)), java.time.LocalDate.of(2026, 11, 21)).orElseThrow());
    }

    @Test
    void readsADayBothWays() {
        assertEquals(java.time.LocalDate.of(2026, 12, 1), BankService.parseDay("2026-12-01").orElseThrow());
        assertEquals(java.time.LocalDate.of(2026, 12, 1), BankService.parseDay(" 01/12/2026 ").orElseThrow());
        assertEquals(java.time.LocalDate.of(2026, 12, 1), BankService.parseDay("1/12/2026").orElseThrow());
        assertTrue(BankService.parseDay("31/02/2026").isEmpty());
        assertTrue(BankService.parseDay("yesterday").isEmpty());
        assertTrue(BankService.parseDay("").isEmpty());
        assertTrue(BankService.parseDay(null).isEmpty());
    }

    @Test
    void statementByMonth() {
        java.time.LocalDateTime nov = java.time.LocalDateTime.of(2026, 11, 20, 9, 0);
        java.time.LocalDateTime dec = java.time.LocalDateTime.of(2026, 12, 2, 9, 0);
        List<Transaction> statement = List.of(
            new Transaction("1", "A", null, Transaction.TransactionType.DEPOSIT, money("100"), money("100"), "pay", nov),
            new Transaction("2", "A", "B", Transaction.TransactionType.TRANSFER_OUT, money("30"), money("70"), "rent", nov.plusDays(1)),
            new Transaction("3", "A", null, Transaction.TransactionType.WITHDRAWAL, money("80"), money("-10"), "cash", dec),
            new Transaction("4", "A", "B", Transaction.TransactionType.TRANSFER_IN, money("10"), money("0"), "back", dec.plusDays(1))
        );
        List<BankService.Month> months = BankService.byMonth(statement);
        // newest first, each with its own in and out
        assertEquals(List.of(java.time.YearMonth.of(2026, 12), java.time.YearMonth.of(2026, 11)),
            months.stream().map(BankService.Month::month).toList());
        assertEquals(money("10.00"), months.get(0).moneyIn());
        assertEquals(money("80.00"), months.get(0).moneyOut());
        assertEquals(money("-70.00"), months.get(0).net());
        assertEquals(money("70.00"), months.get(1).net());
        assertTrue(BankService.byMonth(List.of()).isEmpty());
    }

    @Test
    void findsAccountByIdOrCpf() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("0"));
        assertEquals(maria.getId(), service.findByIdOrCpf(maria.getId().toLowerCase()).orElseThrow().getId());
        assertEquals(maria.getId(), service.findByIdOrCpf("529.982.247-25").orElseThrow().getId());
        assertTrue(service.findByIdOrCpf(CPF_JOAO).isEmpty());
        assertTrue(service.findByIdOrCpf("nope").isEmpty());
    }

    @Test
    void findsOpenAccountsByPartOfTheName() {
        Account maria = service.openAccount("Maria Souza", CPF_MARIA, Account.AccountType.CHECKING, money("0"));
        Account joao = service.openAccount("João Souza", CPF_JOAO, Account.AccountType.SAVINGS, money("0"));
        assertEquals(List.of(joao.getId()), service.findByName("joao").stream().map(Account::getId).toList());
        assertEquals(List.of(maria.getId()), service.findByName(" MARIA ").stream().map(Account::getId).toList());
        assertEquals(2, service.findByName("souza").size());
        // one letter matches too much, and a closed account isn't offered
        assertTrue(service.findByName("a").isEmpty());
        service.closeAccount(joao.getId());
        assertEquals(List.of(maria.getId()), service.findByName("souza").stream().map(Account::getId).toList());
    }

    @Test
    void withdrawalsAndTransfersShareTheDailyLimit() {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("10000"));
        Account joao = service.openAccount("João", CPF_JOAO, Account.AccountType.CHECKING, money("0"));

        service.withdraw(maria.getId(), money("3000"), null);
        service.transfer(maria.getId(), joao.getId(), money("1500"));
        assertEquals(money("500.00"), service.availableToday(maria.getId()));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> service.withdraw(maria.getId(), money("600"), null));
        assertTrue(error.getMessage().contains("Still available today: $500.00"));
        // nothing moved on the refused withdrawal
        assertEquals(money("5500.00"), service.findById(maria.getId()).orElseThrow().getBalance());

        // exactly up to the limit is fine, and money coming in doesn't raise it
        service.deposit(maria.getId(), money("1000"), null);
        service.withdraw(maria.getId(), money("500"), null);
        assertThrows(IllegalStateException.class, () -> service.transfer(maria.getId(), joao.getId(), money("0.01")));

        // the other account has its own limit
        service.withdraw(joao.getId(), money("1500"), null);
    }

    @Test
    void listsAccountsWithNoMovementSinceADay() throws SQLException {
        Account maria = service.openAccount("Maria", CPF_MARIA, Account.AccountType.CHECKING, money("100"));
        Account joao = service.openAccount("Joao", CPF_JOAO, Account.AccountType.SAVINGS, BigDecimal.ZERO);
        java.time.LocalDateTime now = java.time.LocalDateTime.now();

        // nothing is quiet since an hour ago, everything is quiet since tomorrow
        assertTrue(service.quietSince(now.minusHours(1)).isEmpty());
        assertEquals(2, service.quietSince(now.plusDays(1)).size());

        // Maria's money last moved 200 days ago, Joao (never moved) opened 100 days ago
        try (java.sql.Statement st = conn.createStatement()) {
            st.executeUpdate("UPDATE transactions SET created_at = '" + now.minusDays(200) + "' WHERE account_id = '" + maria.getId() + "'");
            st.executeUpdate("UPDATE accounts SET created_at = '" + now.minusDays(100) + "' WHERE id = '" + joao.getId() + "'");
        }
        List<BankService.Quiet> quiet = service.quietSince(now.minusDays(90));
        assertEquals(List.of(maria.getId(), joao.getId()), quiet.stream().map(q -> q.account().getId()).toList());
        assertEquals(200, quiet.get(0).daysQuiet(now.toLocalDate()));
        assertEquals(1, service.quietSince(now.minusDays(150)).size());

        // a deposit wakes Maria's account up, and a closed account isn't listed
        service.deposit(maria.getId(), money("10"), null);
        service.closeAccount(joao.getId());
        assertTrue(service.quietSince(now.minusDays(90)).isEmpty());
    }
}
