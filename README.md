# Banking System

![Tests](https://github.com/ViniciuscLemos/banking-system-java/actions/workflows/tests.yml/badge.svg)

A simple bank that runs in the terminal, written in Java with SQLite (JDBC).

You can open an account, deposit, withdraw, transfer between accounts, see the statement and close an account (if there's money left in it, it asks which account gets it and moves it in the same step). The data is saved to a `bank.db` file, so it's still there when you open the program again.

## Running

You need JDK 17 and Maven.

```bash
mvn package
java -jar target/banking-system.jar
```

The first time it runs, it creates two sample accounts for you to play with.

To run only the tests:

```bash
mvn test
```

## What it looks like

A withdrawal, a typo in the amount and the statement, with money in shown in green and money out in red (and the total of each at the bottom, split by month when the statement covers more than one, so you can see which month the money went, and the three people who got the most of the transfers, by name, with how much and how many times). It also asks if you want only the last N days or only the lines with some text ("rent" finds every rent transfer, accents and case don't matter), and at the end it can save the statement as a CSV that opens straight in a spreadsheet (plain numbers, money out negative):

![A withdrawal, an invalid amount and the statement in the terminal](docs/screenshot.png)

Opening an account (the CPF check digits are validated, so a made-up number is refused), a transfer and the account list:

![Opening an account with an invalid CPF, then a valid one, a transfer and the list of accounts](docs/screenshot-accounts.png)

Wherever it asks for the account you can type the ID, the CPF (with or without the dots) or part of the holder's name, since nobody remembers an ID like `B9117A50`. A name that fits more than one open account lists them with a number to pick (`joao` finds João, accents and case don't matter). Right after that, the program shows whose account it is. If you get the ID wrong, you find out right away, not after typing the amount. And the transfer only happens after you confirm seeing the name of who's getting the money. It can also take a note, like "rent", that shows up on both statements. The people the account sent money to lately are listed with a number, so the second transfer to the same person is just typing `1`. If the same amount already went to that person today, it says so with the time before asking to confirm, for the transfer that looked like it didn't go through the first time.

"Pay several people at once" is for salaries or everyone's share of a trip: type the people one by one (Enter repeats the last amount), check the list with the total and confirm once. Either everybody gets paid or nobody does. If the money doesn't cover the whole list, it goes over the daily limit or one of the accounts was closed, nothing moves, so there's no half-paid list to sort out later.

"Return a transfer" sends money back to whoever sent it: pick one of the last transfers received, all of it or a part. There's no account to type, so it can't go to a third person, and it never returns more than what came in, counting what was already sent back. It shows on both statements as a transfer with the code of the original one, and counts toward the daily limit.

"Balance on a date" answers how much the account had at the end of a given day (`2026-12-01` or `01/12/2026`), from the balance after the last line up to then, and how much it changed since. Useful when the month doesn't add up or a bill comes back.

"Fix the holder's name" is for the typo made when the account was opened, or a name that changed after a marriage. The same rules as opening (no blank name, extra spaces taken out), only for open accounts, and the statement lines already written keep the name they had, like a printed statement would.

"Accounts with no movement" lists the open accounts where no money came in or went out in the last 90 days (or however many you type), the one quiet the longest first, with the balance and the day of the last movement. An account that never moved counts from the day it was opened. Banks keep an eye on these dormant accounts, and the total at the bottom says how much money is just sitting there.

On Windows, if accented names look weird in the terminal, run `chcp 65001` first.

The colors only show up in a real terminal, so `java -jar banking-system.jar > out.txt` gives a clean file. Set `NO_COLOR=1` to turn them off or `FORCE_COLOR=1` to keep them when piping.

## Some decisions

- I used `BigDecimal` for money instead of `double`, because `double` has rounding errors (like `0.1 + 0.2` being `0.30000000000000004`).
- The transfer runs inside a database transaction: either both accounts are updated, or neither is.
- At most $5,000 can leave an account per day, counting withdrawals and transfers out together, the way banks limit the damage of a stolen card. Deposits don't raise it back, and the statement shows how much is still available today.
- Each account is tied to a CPF (the Brazilian taxpayer ID). It's validated by its check digits, and you can't open two accounts with the same CPF.
- When typing amounts, you can use `1500`, `1500.50` or `1,500.50`, and also the Brazilian `1500,50` and `1.500,50`.

## Structure

I split it into layers:

```
Main (menu) -> BankService (rules) -> BankRepository (SQL) -> SQLite
```

```
src/main/java/bank/
  Main.java
  model/        Account, Transaction, Money
  repository/   BankRepository
  service/      BankService, Cpf
src/test/java/bank/
```
