# obs-currency-exchange-service

Купівля, продаж і конвертація валюти між власними рахунками компанії. Сервіс веде заявку від чернетки до результату банку: перевіряє її, фіксує вміст для підпису, надсилає в банк і зберігає фактичні курс та суми. Гроші він не рухає: проводки створює банк, а рухи за рахунками надходять звичайним шляхом через `obs-payment-service`.

Java 25, Spring Boot 4.0.11, PostgreSQL 18 (схема `exchange`), gRPC з mTLS, TLS 1.3 з `X25519MLKEM768`.

## Життєвий цикл

`DRAFT → READY → AUTHORIZED → QUEUED → SENDING → IN_BANK → EXECUTED | REJECTED`

- `CANCELLED` — можливий до відправлення: з `DRAFT`, `READY`, `AUTHORIZED`, а також з `FAILED`, коли банк довів, що не отримав заявки. Номер документа тоді звільняється.
- `OUTCOME_UNKNOWN` — усі спроби лишилися без відповіді, тож банк міг прийняти заявку. Сервіс далі питає банк (`LookupExchange`) і нічого не надсилає. `retry` лише повторює запитання негайно; номер документа лишається зайнятим.
- `FAILED` — банк відмовив до прийняття або довів, що не отримав заявки (`DISPATCH_ATTEMPTS_EXHAUSTED`). Повтор (`retry`) дозволено лише в другому випадку.

| Дія | Метод | Право в Access |
|---|---|---|
| Курси НБУ | `GET /rates?currencies=USD,EUR` | автентифікований користувач |
| Орієнтовний розрахунок | `GET /quote?debitCurrency&creditCurrency&amountSide&amountMinor` | автентифікований користувач |
| Підстави для операції | `GET /grounds?dealType=BUY` | автентифікований користувач |
| Список, заявка, історія | `GET /orders`, `/orders/{id}`, `/orders/{id}/history` | `PAYMENTS_READ/READ` |
| Перевірка без зміни стану | `GET /orders/{id}/check` | `PAYMENTS_READ/READ` |
| Створити, замінити, зафіксувати | `POST /orders`, `PUT /orders/{id}`, `POST …/ready` | `PAYMENTS_CREATE/CREATE` |
| Відкрити підпис, прийняти підпис | `POST …/signing`, `POST …/authorize` | `PAYMENTS_APPROVE/APPROVE` |
| Відправити, повторити | `POST …/submit`, `POST …/retry` | `PAYMENTS_SEND/SEND` |
| Скасувати | `POST …/cancel` | `PAYMENTS_CANCEL/CANCEL` |

Базовий шлях — `/api/v1/currency-exchange`. Зміни потребують `Idempotency-Key`, а дії над наявною заявкою ще й `{"expectedRevision": n}`. Повтор із тим самим ключем повертає поточний стан заявки; невдалий запит ключа не займає. Тип ресурсу для Access і аудиту — `CURRENCY_EXCHANGE`.

## Заявка

```json
{
  "dealType": "BUY", "documentNumber": "12", "documentDate": "2026-12-23",
  "debitAccountId": "…", "debitCurrency": "UAH",
  "creditAccountId": "…", "creditCurrency": "USD",
  "amountSide": "CREDIT", "amountMinor": 1000000,
  "rateType": "MARKET", "settlement": "SPOT",
  "groundCode": "010",
  "contract": {"number": "EXP-7", "date": "2026-10-01"},
  "documents": [{"type": "Інвойс", "number": "INV-1", "date": "2026-12-20", "amountMinor": 1000000, "currency": "USD"}],
  "purpose": "Обладнання за контрактом EXP-7"
}
```

- Суми — цілі числа в мінорних одиницях валюти. `amountSide` каже, яку сторону замовлено: скільки списати чи скільки отримати.
- `rateType`: `MARKET` — курс банку під час виконання; `FIXED` — погоджений з банком `fixedRate`. Для купівлі та продажу це гривні за одиницю валюти, для конвертації — одиниці валюти зарахування за одиницю валюти списання.
- `settlement`: `TOD`, `TOM`, `SPOT` або `FORWARD` із `settlementDate`. `SWAP` не підтримується: він має дві частини з окремими результатами.
- `groundCode` — довідник НБУ `kod_f092`. Обов'язковий для купівлі й конвертації. Коди для фізичних осіб і власних операцій банку відхиляються. `010`, `020`, `030`, `035` вимагають контракт і хоча б один документ. Це правило сервісу, перенесене з моноліту на коди НБУ; банк має його підтвердити.
- `operationCode` — необов'язковий код `kl_r040`.
- `documents` — реквізити, до п'яти; файли сервіс не приймає.

## Перевірки перед підписом і відправленням

Помилки (`ERROR`) блокують, попередження (`WARNING`) показуються.

- Рахунки належать компанії, активні, валюти збігаються; ліміт списання перевіряє Account.
- Коди підстави й операції є в довідниках. Якщо довідник недоступний — попередження.
- Потреба у валюті: купівля блокується, якщо на видимих користувачу активних рахунках уже досить цієї валюти. Пояснення в `ownFundsExemption` перетворює це на попередження, а рішення лишається за банком.
- Недостатній залишок і погоджений курс, що відрізняється від офіційного більш ніж на 5%, — попередження.
- Дата валютування рахується за вихідними та довідником `non_working_days`. Після `EXCHANGE_CUT_OFF` заявка переходить на наступний банківський день.

Орієнтовні суми рахуються за офіційним курсом НБУ. **Це не комерційний курс банку**: його й комісію повідомляє банк у результаті.

## Підпис

`ready` фіксує точні байти: номер заявки, IBAN обох рахунків і всі умови. `signing` реєструє їх в eSign з `use_signature_matrix`: **підписантів і потребу в коді визначає матриця підписів компанії**, як для платежів. Повторний виклик повертає той самий запит, тож інші підписанти беруть `signing.requestId` і підписують у `/api/v1/esign/requests/{requestId}`. Запит діє 23 години.

Коли матрицю завершено, `authorize` звіряє із заявкою і зберігає доказ: спільний конверт, підпис кожної людини та її власні підписані байти. Без матриці — `SIGNATURE_MATRIX_NOT_CONFIGURED`.

Раніше вистачало підпису одного користувача. Міграція V2 повертає в `READY` заявки, які так підписали, але ще не надсилали в банк: їх треба підписати знову (`SIGNATURE_RECALLED` в історії). Заявки, які банк міг отримати, зберігають старий доказ і надсилаються без `matrix_session_id`. Зупиніть старі екземпляри до міграції, а eSign оновлюйте після цього сервісу: нова версія відмовляє в підписі без матриці.

## Банк

Контракт — [`exchange_bank.proto`](api/src/main/proto/obs/exchange/v1/exchange_bank.proto). Адаптера банку ще немає; без `EXCHANGE_BANK_ADDRESS` відправлені заявки чекають у черзі й не витрачають спроб.

- `ExchangeBankConnector.SubmitExchange` реалізує адаптер. `order_id` — постійний ключ проти дублів. Невідомий результат завжди `retryable`.
- `ExchangeBankConnector.LookupExchange` теж реалізує адаптер, це обов'язково: перед кожним повторним відправленням сервіс питає, що сталося з попереднім. Лише `NOT_ACCEPTED` дозволяє надіслати знову, тож його можна повертати тільки з гарантією, що запізнілий запит не буде виконано. Коли запису немає, відповідайте `UNKNOWN`.
- `ExchangeBankEventService.ReportExchangeResult` реалізує цей сервіс. Повтор `event_id` безпечний; `ABORTED` означає «повторити пізніше». З `content_hash` результат приймається, навіть якщо відповідь на відправлення втрачено.
- Факт банку зберігається, навіть якщо не збігається із заявкою; розбіжності перелічено в `execution.discrepancies`.

## Запуск

```bash
./scripts/verify.sh
docker build -f Dockerfile -t obs-currency-exchange-service:0.1.0 ..
```

HTTP — `8103`, gRPC — `9103`.

| Змінна | Значення |
|---|---|
| `EXCHANGE_DB_URL`, `EXCHANGE_DB_USERNAME`, `EXCHANGE_DB_PASSWORD` | власна база |
| `EXCHANGE_TLS_CERTIFICATE`, `EXCHANGE_TLS_PRIVATE_KEY`, `EXCHANGE_TLS_CA` | сервер gRPC |
| `EXCHANGE_AUTH_ADDRESS`, `EXCHANGE_ACCESS_ADDRESS`, `EXCHANGE_ACCOUNT_ADDRESS`, `EXCHANGE_REFERENCE_ADDRESS`, `EXCHANGE_ESIGN_ADDRESS` | сусідні сервіси, усі обов'язкові |
| `EXCHANGE_DEPENDENCY_TLS_CERTIFICATE`, `…_PRIVATE_KEY`, `…_CA` | основна ідентичність клієнта |
| `EXCHANGE_EVIDENCE_TLS_CERTIFICATE`, `EXCHANGE_EVIDENCE_TLS_PRIVATE_KEY` | окрема ідентичність для читання доказів підпису |
| `EXCHANGE_BANK_ADDRESS`, `EXCHANGE_BANK_TLS_CERTIFICATE`, `…_PRIVATE_KEY`, `…_CA` | адаптер банку; усі разом або жодної |
| `EXCHANGE_BANK_CONNECTORS` | SPIFFE URI адаптера, якому дозволено повідомляти результат |
| `EXCHANGE_CUT_OFF` | `16:00` за Києвом; узгодити з банком |
| `EXCHANGE_DISPATCH_RECONCILE_DELAY` | `PT15M`: як часто питати банк про заявку з невідомим результатом |
| `EXCHANGE_KAFKA_BOOTSTRAP_SERVERS` | аудит у `obs.audit.events.v1` |
| `EXCHANGE_TEST_SIGNING_ENABLED` | тестові погодження, лише профілі `dev`/`test` |

Основну ідентичність додайте до `AUTH_SESSION_READERS`, `ACCESS_RESOURCE_CALLERS`, `REFERENCE_READERS`, `ESIGN_DOCUMENT_OWNERS` і `ACCOUNT_DELEGATED_CALLERS`; ідентичність доказів — лише до `ESIGN_EVIDENCE_READERS`.
