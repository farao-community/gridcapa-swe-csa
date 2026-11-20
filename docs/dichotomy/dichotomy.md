# GridCapa SWE CSA Dichotomy

This documentation details the implementation of the dichotomy algorithm in the `csa-runner-app` module to find the minimum
counter-trading (CT) volumes needed to make both SWE borders
(FR‑ES and PT‑ES) secure. It also explains how that dichotomy search is implemented on top of
[OpenRAO](https://github.com/powsybl/powsybl-open-rao) here.


## 1. Motivation

OpenRAO currently does **not** natively support the optimization of CT remedial actions in its **CASTOR** optimize. However, CT RAs are available as an option to ensure N-1 grid security for the SWE region's CSA process. Because of this gap, the concept of dichotomy is introduced here in the `csa-runner-app`. OpenRAO is purely as a security oracle in this implementation. At any given exchange volumes at both SWE borders, OpenRAO is used to check if the N-1 network security can be guaranteed through the application of available remedial actions. As the counter-trading actions are *not* supported in the RAO, the optimization of such actions is handled by the dichotomy.

## 2. Algorithm

`DichotomyRunner.runDichotomy` implements the required three phases: check if CT is needed at all, bound it with a "worst case"
maximum, then run dichotomy (a bisection-based algorithm) down to the minimum. The objective is to find the least amount of CT that must be activated at both SWE borders to ensure the grid security.

```mermaid
flowchart TD
    A["Import network, CRACs and GLSK"] --> B{"4 CT range actions<br/>in the CRACs?"}
    B -- no --> B1["Run RAO once on<br/>the base-case network"]
    B1 --> Z(["Return results"])
    B -- yes --> C["Run RAO on the<br/>base-case network"]
    C --> D{"Both borders<br/>secure?"}
    D -- yes --> Z
    D -- no --> E["Compute max CT<br/>per insecure border"]
    E --> F["Apply max CT and<br/>run RAO"]
    F --> H{"Both borders secure<br/>with max CT?"}
    H -- no --> H1["Stop: max CT cannot<br/>secure the network"]
    H1 --> Z
    H -- yes --> I["Search space per border:<br/>[0, max CT]"]
    I --> J["Run dichotomy"]
    J --> Z
```

### 2.1 Step 1: Base-Case Evaluation:

A RAO is run once on the base-case network, in parallel for the FR‑ES and PT‑ES borders. If both borders are already secure, results are returned. If the CRACs don't contain the four expected counter-trading remedial actions (two directions for both borders), the application
logs a warning, runs RAO once on the base-case network, and returns that results.

### 2.2 Step 2: Maximum CT Evaluation:

For each insecure border, the largest feasible CT
volume that can physically be applied is computed. It is done taking into account:

- the admissible setpoint range of the two opposite `CounterTradeRangeAction`
  declared in the CRAC for that border (e.g. `FR→ES` and `ES→FR`), and
- the absolute value of the initial exchange on that border. We cannot
  counter-trade more than the initial exchange that actually exists on any given border.

A border that is already secure at CT = 0 keeps an upper bound of `0` (no CT is applied on that 
border). The maximum CT volumes are then applied together to the network and a RAO is run on both borders.

If at least one border is still insecure with the maximum CT volume, the dichotomy is **not** launched.

### 2.3 Step 3: Dichotomy (bisecting down to the minimum):

If the network is insecure with **no** CT applied and secure with the **maximum** CT volume(s) applied, both boundary points are taken as the feasible search-space to find the lowest CT amount(s) which would lead to the network's security.

At each dichotomy iteration, the CT volume to be activated on each SWE border $b$ is the midpoint between the CT volume of
the lowest secure step and the CT volume of the highest insecure step for that border:

$$\begin{equation}
CT_b = \frac{CT_{b,secure} + CT_{b,insecure}}{2}
\end{equation}$$

where:

- $CT_b$ is the CT volume to be activated on border $b$;
- $CT_{b,secure}$ is the CT volume of the lowest secure step for border $b$;
- $CT_{b,insecure}$ is the CT volume of the highest insecure step for border $b$.

Each iteration runs as follows:

1. Compute the CT volume of each border with the formula above. A border that has already converged keeps its lowest secure
   CT volume while the other border's search space is bisected.
2. Apply the CT volume(s) to the network.
3. Run RAO in parallel on both borders for that network state.
4. Update the bounds of each border. If the border is secure, the tried volume becomes its new 
   lowest secure step, otherwise it becomes its new highest insecure step.
5. If both borders come back secure, this pair of CT volumes becomes the new best known secure solution.
6. Repeat until both borders satisfy their exit condition: the gap between their lowest secure and highest insecure steps is
   below `precision`, or `max-iterations-by-border` is reached.

## 3. Configuration

The CSA dichotomy is configured by two Spring application properties, under `dichotomy-parameters.index` in
`csa-runner-app/src/main/resources/application.yml`:

| Property | Default | Description |
|---|---|---|
| `precision` | `10` | MW gap between the lowest secure and highest insecure volumes below which a border is considered converged. |
| `max-iterations-by-border` | `10` | Maximum number of RAOs allowed per border before the dichotomy is forced to stop and return the best secure result found. The base-case and maximum-CT runs count towards this limit. |

## 4. Examples

The examples here illustrate exactly the functioning of the SWE CSA dichotomy algorithm here. 

### 4.1 CT can secure the network

Consider a network state with:

- Initial exchanges: PT->ES = 450 MW, FR->ES = 100 MW
- CT range-action limits: `[-300, +300]` MW on both borders
- `precision` = 3 MW, `max-iterations-by-border` = 10
- Both SWE borders are insecure in the base case, and the network becomes secure with at least 200 MW of CT on PT‑ES and
  4 MW of CT on FR‑ES.

The maximum CT volumes are 300 MW on PT‑ES (bounded by the range-action limit) and 100 MW on FR‑ES (bounded by the initial
exchange). The dichotomy then runs as follows:

| Iteration | CT tried (PT‑ES, FR‑ES) | PT‑ES | FR‑ES | Best secure solution (PT‑ES, FR‑ES) |
|---|---|---|---|---|
| Base case | (0, 0) | insecure | insecure | – |
| Max CT | (300, 100) | secure | secure | **(300, 100)** |
| 1 | (150, 50) | insecure | secure | (300, 100) *(unchanged)* |
| 2 | (225, 25) | secure | secure | **(225, 25)** |
| 3 | (187.5, 12.5) | insecure | secure | (225, 25) *(unchanged)* |
| 4 | (206.3, 6.3) | secure | secure | **(206.3, 6.3)** |
| 5 | (196.9, 3.1) | insecure | insecure | (206.3, 6.3) *(unchanged)* |
| 6 | (201.6, 4.7) | secure | secure | **(201.6, 4.7)** — FR‑ES converged (gap 1.6 MW < 3 MW) |
| 7 | (199.2, 4.7) | insecure | secure *(held at lowest secure value)* | (201.6, 4.7) *(unchanged)* — PT‑ES converged (gap 2.3 MW < 3 MW) |

Both borders converged, so the dichotomy stops and returns **201.6 MW** of CT on PT‑ES and **4.7 MW** on FR‑ES.

### 4.2 Maximum CT cannot secure the network

Same network, but this time PT‑ES needs at least 350 MW of CT to become secure, which is above its maximum of 300 MW:

| Iteration | CT tried (PT‑ES, FR‑ES) | PT‑ES | FR‑ES | Outcome |
|---|---|---|---|---|
| Base case | (0, 0) | insecure | insecure | – |
| Max CT | (300, 100) | insecure | secure | Stop: no dichotomy |

Since the largest CT volume cannot secure PT‑ES, no smaller volume can, so the dichotomy is not launched.
