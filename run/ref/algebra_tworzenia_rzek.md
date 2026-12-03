# Algebra Tworzenia Rzek: Formalizm Matematyczny, Topologia i Dynamika Ewolucji Krajobrazu

Powstawanie rzek i sieci rzecznych to zjawisko na styku teorii grafów, algebry liniowej, równań różniczkowych cząstkowych (PDE) oraz mechaniki płynów. Poniższy dokument przedstawia kompletny aparat matematyczny opisujący ten proces — od pojedynczej kropli deszczu na dyskretnej siatce wysokościowej, po wielkoskalową ewolucję dorzeczy i meandrowanie koryt.

---

## 1. Fundamenty Topologiczne i Algebra Macierzowa Spływu

Rozważmy powierzchnię terenu opisaną funkcją wysokości $z(x, y, t)$ na obszarze $\Omega \subset \mathbb{R}^2$. W ujęciu dyskretnym teren reprezentujemy jako siatkę $N$ węzłów (komórek) $V = \{1, 2, \dots, N\}$, z przypisanym wektorem wysokości $\mathbf{z} \in \mathbb{R}^N$.

### 1.1. Graf Spływu (Directed Acyclic Graph)
Woda spływa zgodnie z ujemnym gradientem wysokości $-\nabla z$. Dla każdego węzła $i \in V$ definiujemy zbiór sąsiadów $N(i)$. Nachylenie (spadek) między węzłem $i$ a sąsiadem $j \in N(i)$ wynosi:

$$S_{ij} = \frac{z_i - z_j}{d_{ij}}$$

gdzie $d_{ij} = \|\mathbf{x}_i - \mathbf{x}_j\|_2$ to odległość euklidesowa między środkami komórek.

Tworzymy skierowany graf acykliczny (DAG) $G = (V, E)$, w którym krawędź $(i, j) \in E$ istnieje, jeśli woda z węzła $i$ odpływa do węzła $j$. Warunkiem koniecznym braku cykli w grafie (w przypadku braku lokalnych minimów, tzw. *sinks*, które usuwa się algorytmami wypełniania zagłębień, np. Priority-Flood) jest monotoniczność wysokości wzdłuż krawędzi:

$$(i, j) \in E \implies z_i > z_j$$

### 1.2. Macierz Spływu i Algebra Akumulacji Zlewni
Zdefiniujmy **macierz spływu** (ang. *flow routing matrix*) $\mathbf{M} \in \mathbb{R}^{N \times N}$, której element $M_{ij} \in [0, 1]$ określa ułamek wody opuszczającej węzeł $i$ i trafiającej bezpośrednio do węzła $j$.

* **Model D8 (Single Flow Direction — SFD):** Cała woda trafia do jednego sąsiada o największym spadku:
  $$j^* = \arg\max_{j \in N(i)} S_{ij}, \quad M_{ij} = \begin{cases} 1 & \text{jeśli } j = j^* \text{ oraz } S_{ij^*} > 0 \\ 0 & \text{w przeciwnym razie} \end{cases}$$
* **Model MFD (Multiple Flow Direction):** Woda rozdziela się proporcjonalnie do potęgi spadku (parametr zbieżności $p \ge 1$):
  $$M_{ij} = \frac{\max(0, S_{ij})^p}{\sum_{k \in N(i)} \max(0, S_{ik})^p}$$

Macierz $\mathbf{M}$ jest macierzą substochastyczną (suma wiersza wynosi $1$ dla węzłów wewnętrznych i $0$ dla ujść na brzegu domeny). Ponieważ graf $G$ jest acykliczny, istnieje taka permutacja indeksów (sortowanie topologiczne), dla której macierz $\mathbf{M}$ jest **ściśle górnotrójkątna**, a zatem **nilpotentna**:

$$\exists k \le N : \quad \mathbf{M}^k = \mathbf{0}$$

Niech $\mathbf{a}_0 \in \mathbb{R}^N$ będzie wektorem powierzchni własnej każdej komórki (lub lokalnego opadu efektywnego $P_i \cdot \Delta x \Delta y$). Wektor **powierzchni zlewni** (akumulacji spływu) $\mathbf{A} \in \mathbb{R}^N$ spełnia fundamentalne równanie algebry sieci rzecznych:

$$\mathbf{A} = \mathbf{a}_0 + \mathbf{M}^T \mathbf{A}$$

Przekształcając równanie, otrzymujemy jawną postać rozwiązania poprzez szereg Neumanna:

$$(\mathbf{I} - \mathbf{M}^T)\mathbf{A} = \mathbf{a}_0 \implies \mathbf{A} = (\mathbf{I} - \mathbf{M}^T)^{-1} \mathbf{a}_0 = \left( \sum_{k=0}^{N-1} (\mathbf{M}^T)^k \right) \mathbf{a}_0$$

W powyższym szeregu składnik $(\mathbf{M}^T)^k \mathbf{a}_0$ reprezentuje wodę docierającą do danego punktu dokładnie po $k$ krokach sieci rzecznej. Jeśli uwzględnimy lokalny opad efektywny $P(\mathbf{x})$, wektor **przepływu objętościowego** $\mathbf{Q}$ (w $\text{m}^3/\text{s}$) wyraża się analogicznie:

$$\mathbf{Q} = (\mathbf{I} - \mathbf{M}^T)^{-1} (\mathbf{P} \odot \mathbf{a}_0)$$

gdzie $\odot$ oznacza iloczyn Hadamarda (mnożenie po współrzędnych).

---

## 2. Topologia i Prawa Skalowania Sieci Rzecznych

Gdy sieć rzeczna zostanie wyodrębniona (np. przez warunek progowy $A_i > A_{\text{crit}}$ lub $A_i S_i^2 > C_{\text{crit}}$), tworzy ona drzewo zakorzenione w ujściu rzeki.

### 2.1. Algebra Rzędowości Strahlera i Shreve'a
Dla każdego węzła $v$ o zbiorze dopływów (dzieci w drzewie) $C(v)$:

1. **Rząd Strahlera** $\omega(v)$:
   $$\omega(v) = \begin{cases} 1 & \text{jeśli } C(v) = \emptyset \text{ (źródło)} \\ \max_{u \in C(v)} \omega(u) + 1 & \text{jeśli co najmniej dwa dopływy mają ten sam maksymalny rząd} \\ \max_{u \in C(v)} \omega(u) & \text{w przeciwnym razie} \end{cases}$$

2. **Wielkość Shreve'a** $\mu(v)$ (addytywna):
   $$\mu(v) = \begin{cases} 1 & \text{jeśli } C(v) = \emptyset \\ \sum_{u \in C(v)} \mu(u) & \text{w przeciwnym razie} \end{cases}$$

### 2.2. Prawa Hortona i Prawo Hacka
Naturalne sieci rzeczne wykazują silną samopodobność (strukturę fraktalną), opisaną przez prawa Hortona. Dla rzędów Strahlera $\omega = 1, 2, \dots, \Omega$:

* **Współczynnik bifurkacji** $R_B$:
  $$R_B = \frac{N_\omega}{N_{\omega+1}} \approx 3.0 - 5.0$$
* **Współczynnik długości** $R_L$:
  $$R_L = \frac{\bar{L}_{\omega+1}}{\bar{L}_\omega} \approx 1.5 - 3.0$$
* **Współczynnik powierzchni** $R_A$:
  $$R_A = \frac{\bar{A}_{\omega+1}}{\bar{A}_\omega} \approx 3.0 - 6.0$$

Z praw tych wynika **wymiar fraktalny sieci rzecznej** $D_f$:

$$D_f = \frac{\ln R_B}{\ln R_L}$$

Ponadto długość głównego cieku $L$ skaluje się z powierzchnią zlewni $A$ zgodnie z **prawem Hacka**:

$$L = c \cdot A^h$$

gdzie wykładnik Hacka $h \approx 0.56 - 0.60$ (dla geometrii idealnie euklidesowej byłoby $h = 0.5$; nadwyżka wynika z wydłużenia dorzeczy i krętości koryt).

---

## 3. Równania Ewolucji Krajobrazu (PDE)

Rzeki nie tylko płyną po terenie — one go aktywnie rzeźbią. Ewolucję wysokości terenu $z(\mathbf{x}, t)$ w czasie opisuje równanie ciągłości masy (ang. *Landscape Evolution Model*, LEM):

$$\frac{\partial z}{\partial t} = U(\mathbf{x}, t) - E_{\text{fluv}}(\mathbf{x}, t) + E_{\text{hill}}(\mathbf{x}, t)$$

gdzie:
* $U$ — tempo wypiętrzania tektonicznego $[\text{m}/\text{s}]$,
* $E_{\text{fluv}}$ — erozja rzeczna (fluwialna),
* $E_{\text{hill}}$ — procesy stokowe (dyfuzja gruntu).

### 3.1. Prawo Mocy Strumienia (Stream Power Law — SPL)
Dla koryt skalnych (ang. *detachment-limited*, gdzie cały zerodowany materiał jest natychmiast wynoszony) tempo wcinania się rzeki jest proporcjonalne do mocy strumienia przypadającej na jednostkę powierzchni dna:

$$E_{\text{fluv}} = K \cdot A^m \cdot |\nabla z|^n$$

gdzie:
* $K$ — współczynnik podatności skał na erozję (erozyjność podłoża),
* $A$ — powierzchnia zlewni (będąca miarą przepływu $Q \propto A$),
* $|\nabla z| = S$ — lokalny spadek terenu wzdłuż cieku,
* $m, n$ — bezwymiarowe wykładniki empiryczne (typowo $m \approx 0.5$, $n \approx 1.0$, a ich stosunek $\theta = m/n \approx 0.45 - 0.5$ nazywamy **wskaźnikiem wklęsłości profilu rzeki**).

### 3.2. Dyfuzja Stokowa (Hillslope Diffusion)
Na stokach, gdzie nie ma skoncentrowanego przepływu wody, materiał skalny przemieszcza się w dół zgodnie z prawem Ficka (pełzanie gruntu, spłukiwanie):

$$E_{\text{hill}} = D \nabla^2 z = D \left( \frac{\partial^2 z}{\partial x^2} + \frac{\partial^2 z}{\partial y^2} \right)$$

gdzie $D$ to współczynnik dyfuzji stokowej $[\text{m}^2/\text{s}]$.

### 3.3. Pełne Równanie Ewolucji i Profil Równowagi
Łącząc oba mechanizmy, otrzymujemy podstawowe równanie geomorfologii dynamicznej:

$$\frac{\partial z}{\partial t} = U - K A^m |\nabla z|^n + D \nabla^2 z$$

W stanie równowagi dynamicznej ($\frac{\partial z}{\partial t} = 0$) dla samej rzeki (pomijając dyfuzję) zachodzi **prawo Flinta**:

$$S = \left( \frac{U}{K} \right)^{1/n} A^{-m/n} = k_s \cdot A^{-\theta}$$

gdzie $k_s = (U/K)^{1/n}$ to wskaźnik stromości koryta (ang. *steepness index*). Równanie to dowodzi, dlaczego podłużny profil dojrzałej rzeki ma charakterystyczny, wklęsły kształt — im dalej w dół rzeki (większe $A$), tym mniejszy jest jej spadek $S$.

### 3.4. Transport Osadów i Równanie Exnera (Koryta Aluwialne)
W rzekach nizinnych (aluwialnych) kluczowa jest równowaga między erozją a akumulacją (depozycją). Zmianę wysokości dna opisuje **równanie Exnera**:

$$(1 - \lambda_p) \frac{\partial z}{\partial t} = -\nabla \cdot \mathbf{q}_s$$

gdzie $\lambda_p$ to porowatość osadu, a $\mathbf{q}_s$ to wektor strumienia transportowanego rumowiska. W ujęciu transportowo-limitowanym (ang. *transport-limited*) strumień ten zależy od nadwyżki naprężenia ścinającego (wzór Meyera-Petera i Müllera):

$$q_s = \alpha \cdot (\tau^* - \tau^*_c)^{3/2}$$

---

## 4. Hydraulika i Geometria Koryta Rzecznego

Aby przejść od jednowymiarowej linii na mapie do trójwymiarowego koryta o szerokości $W$ i głębokości $H$, stosujemy prawa hydrauliki koryt otwartych.

### 4.1. Równanie Manninga i Ciągłość Przepływu
Średnia prędkość wody $v$ w korycie o spadku $S$ i promieniu hydraulicznym $R_h = \frac{W \cdot H}{W + 2H}$ (dla szerokich rzek $R_h \approx H$) wyraża się wzorem Manninga:

$$v = \frac{1}{n_M} R_h^{2/3} S^{1/2}$$

gdzie $n_M$ to współczynnik szorstkości Manninga (np. $0.03$ dla czystych rzek żwirowych, $0.05$ dla rzek zarośniętych). Przepływ objętościowy wynosi:

$$Q = W \cdot H \cdot v$$

### 4.2. Geometria Hydrauliczna (Leopold i Maddock)
Szerokość $W$, głębokość $H$ oraz prędkość $v$ skalują się potęgowo wraz z przepływem $Q$:

$$W = a Q^b, \qquad H = c Q^f, \qquad v = k Q^m$$

Z zasady zachowania masy ($Q = W \cdot H \cdot v$) wynikają ścisłe więzy algebraiczne na stałe i wykładniki:

$$a \cdot c \cdot k = 1 \qquad \text{oraz} \qquad b + f + m = 1$$

Typowe wartości empiryczne dla rzek w dół biegu to: $b \approx 0.50$, $f \approx 0.40$, $m \approx 0.10$.

### 4.3. Naprężenie Ścinające i Kryterium Shieldsa
Siła, z jaką woda oddziałuje na dno koryta, to denne naprężenie ścinające $\tau_b$:

$$\tau_b = \rho g R_h S$$

gdzie $\rho \approx 1000\ \text{kg/m}^3$ to gęstość wody, a $g \approx 9.81\ \text{m/s}^2$ to przyspieszenie ziemskie. Ruch ziaren o średnicy $D_{50}$ i gęstości $\rho_s \approx 2650\ \text{kg/m}^3$ rozpoczyna się, gdy bezwymiarowy **parametr Shieldsa** $\tau^*$ przekroczy wartość krytyczną $\tau^*_c \approx 0.045 - 0.06$:

$$\tau^* = \frac{\tau_b}{(\rho_s - \rho) g D_{50}} > \tau^*_c$$

---

## 5. Algebra Meandrowania i Dynamika Planimetryczna

Rzeki nizinne nie płyną po linii prostej — na skutek niestabilności hydrodynamicznej (prądów wtórnych na zakolach) rozwijają meandry.

Niech oś rzeki będzie sparametryzowana krzywą $\mathbf{r}(s, t) = (x(s, t), y(s, t))$, gdzie $s$ to długość łuku mierzona wzdłuż biegu rzeki.

### 5.1. Geometria Różniczkowa Koryta
Wektor styczny $\mathbf{T}$, wektor normalny $\mathbf{N}$ oraz krzywizna $\kappa(s)$ spełniają wzory Freneta-Serreta na płaszczyźnie:

$$\mathbf{T} = \frac{\partial \mathbf{r}}{\partial s}, \qquad \frac{\partial \mathbf{T}}{\partial s} = \kappa \mathbf{N}, \qquad \kappa(s) = \frac{x' y'' - y' x''}{\left( (x')^2 + (y')^2 \right)^{3/2}}$$

### 5.2. Model Migracji Ikedy-Parkera-Sawaia (IPS)
Prędkość bocznej migracji brzegu $\zeta(s)$ (w kierunku wektora normalnego $\mathbf{N}$) nie zależy wyłącznie od lokalnej krzywizny $\kappa(s)$, lecz jest splotem krzywizny z odcinka położonego w górę rzeki (efekt bezwładności nurtu).

W zlinearyzowanym modelu IPS (w wersji Howarda-Knutsona) efektywna krzywizna $R_1(s)$ wynosi:

$$R_1(s) = \Omega \kappa(s) + \Gamma \frac{\int_0^\infty \kappa(s - \xi) G(\xi) \, d\xi}{\int_0^\infty G(\xi) \, d\xi}$$

gdzie funkcja wagowa $G(\xi) = e^{-\alpha \xi}$ opisuje zanik wpływu zakoli w górę rzeki, a $\Omega \approx -1$, $\Gamma \approx 2.5$ to stałe empiryczne.

Równanie ewolucji osi rzeki w czasie przyjmuje postać:

$$\frac{\partial \mathbf{r}}{\partial t} = E_0 \cdot R_1(s) \cdot \mathbf{N}(s)$$

gdzie $E_0$ to współczynnik erozji brzegowej.

### 5.3. Tworzenie Starorzeczy (Cutoff)
Gdy krzywa $\mathbf{r}(s, t)$ zbliży się do samej siebie tak, że dla dwóch punktów $s_1, s_2$ (odległych wzdłuż rzeki o $|s_2 - s_1| > L_{\min}$) odległość euklidesowa spełnia warunek:

$$\|\mathbf{r}(s_1, t) - \mathbf{r}(s_2, t)\|_2 \le W$$

następuje **przerwanie szyi meandra** (ang. *neck cutoff*). Odcinek krzywej dla $s \in (s_1, s_2)$ zostaje odłączony od aktywnego grafu spływu, tworząc starorzecze, a punkty $s_1$ i $s_2$ zostają połączone bezpośrednio, co gwałtownie zwiększa lokalny spadek $S$.

---

## 6. Numeryczna Algebra Ewolucji (Algorytm FastScape)

Jawne (ang. *explicit*) rozwiązywanie równania Stream Power Law jest numerycznie niestabilne dla dużych kroków czasowych $\Delta t$ (ze względu na warunek Couranta-Friedrichsa-Lewy'ego). Współczesne symulacje wykorzystują **niejawny (ang. *implicit*) schemat o złożoności liniowej $\mathcal{O}(N)$** (Braun i Willett, 2013).

Dla węzła $i$ oraz jego odbiorcy $j$ (wyznaczonego przez macierz $\mathbf{M}$ w modelu D8) dyskretyzujemy równanie SPL niejawnie w czasie:

$$\frac{z_i^{t+\Delta t} - z_i^t}{\Delta t} = U_i - K A_i^m \left( \frac{z_i^{t+\Delta t} - z_j^{t+\Delta t}}{d_{ij}} \right)^n$$

### Przypadek liniowy ($n = 1$)
Ponieważ przetwarzamy węzły w **odwrotnej kolejności topologicznej** (od ujścia rzeki w górę, ku źródłom), w chwili obliczania nowej wysokości $z_i^{t+\Delta t}$ wartość $z_j^{t+\Delta t}$ dla odbiorcy $j$ jest już znana. Równanie ma wówczas proste rozwiązanie algebraiczne:

$$z_i^{t+\Delta t} = \frac{z_i^t + \Delta t \left( U_i + \frac{K A_i^m}{d_{ij}} z_j^{t+\Delta t} \right)}{1 + \Delta t \frac{K A_i^m}{d_{ij}}}$$

### Przypadek nieliniowy ($n \neq 1$)
Dla dowolnego $n > 0$ definiujemy funkcję pomocniczą $f(z)$ i szukamy jej miejsca zerowego metodą Newtona-Raphsona w kilku iteracjach:

$$f(z) = z - z_i^t - \Delta t U_i + \Delta t K A_i^m \left( \frac{z - z_j^{t+\Delta t}}{d_{ij}} \right)^n = 0$$

$$f'(z) = 1 + n \Delta t K A_i^m \frac{(z - z_j^{t+\Delta t})^{n-1}}{d_{ij}^n}$$

$$z^{(k+1)} = z^{(k)} - \frac{f(z^{(k)})}{f'(z^{(k)})}$$

Dzięki strukturze drzewa spływu, pełna ewolucja całego kontynentu dla pojedynczego kroku czasowego wymaga zaledwie jednego przejścia od ujścia do źródeł (złożoność $\mathcal{O}(N)$) bez konieczności odwracania dużych macierzy.