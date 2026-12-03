# Algebra Rzek Lodowcowych: Systemy Nad-, Śród- i Podlodowcowe

W przeciwieństwie do rzek klasycznych, które rzeźbią skalne podłoże wyłącznie pod wpływem grawitacji, rzeki lodowcowe płyną wewnątrz ośrodka podlegającego **topnieniu termicznemu** oraz **plastycznemu pełzaniu (lepkości)**. Co więcej, woda pod ciśnieniem lodu może płynąć **pod górę** względem ukształtowania dna skalnego.

Poniższy dokument przedstawia kompletny aparat matematyczny opisujący hydrologię lodowców w trzech warstwach: nadlodowcowej (supraglacjalnej), śródlodowcowej (englacjalnej) oraz podlodowcowej (subglacjalnej).

## 1. Fundamentalna Algebra Potencjału Hydraulicznego (Potencjał Shreve'a)

W klasycznej algebrze rzek kierunek spływu wyznacza ujemny gradient wysokości terenu $-\nabla z$. W lodowcu o powierzchni górnej $z_s(x,y)$, podłożu skalnym $z_b(x,y)$ i miąższości $H = z_s - z_b$, kierunek przepływu wody wyznacza ujemny gradient **potencjału hydraulicznego Shreve'a** $\Phi$ $[\text{Pa}]$:

$$
\Phi = \rho_w g z_b + p_w
$$

gdzie $\rho_w \approx 1000\ \text{kg/m}^3$ to gęstość wody, $g \approx 9.81\ \text{m/s}^2$, a $p_w$ to ciśnienie wody.

### 1.1. Ciśnienie Efektywne i Ułamek Flotacji

Ciśnienie nadkładu lodowego (kriostatyczne) na głębokości $H$ wynosi $p_i = \rho_i g H$, gdzie $\rho_i \approx 917\ \text{kg/m}^3$ to gęstość lodu. Definiujemy **ciśnienie efektywne** $N$ (kluczową zmienną sterującą zamykaniem kanałów):

$$
N = p_i - p_w
$$

Wprowadzając bezwymiarowy współczynnik flotacji $f = p_w / p_i \in [0, 1]$, możemy zapisać potencjał Shreve'a jako funkcję geometrii lodowca:

$$
\Phi = \rho_w g z_b + f \rho_i g (z_s - z_b)
$$

Obliczając gradient potencjału $\nabla \Phi$, otrzymujemy fundamentalne równanie kierunkowe hydrologii lodowcowej:

$$
\nabla \Phi = g \left( \rho_w - f \rho_i \right) \nabla z_b + f \rho_i g \nabla z_s
$$

Dla stanu bliskiego flotacji ($f \approx 1$) stosunek wag wynosi:

$$
\frac{f \rho_i}{\rho_w - f \rho_i} = \frac{917}{1000 - 917} \approx 11.05
$$

Oznacza to, że **nachylenie powierzchni lodowca $\nabla z_s$ ma około 11 razy większy wpływ na kierunek płynięcia rzeki podlodowcowej niż nachylenie skalnego dna $\nabla z_b$**. Rzeka podlodowcowa popłynie pod górę po skale, jeśli tylko powierzchnia lodu opada w tym kierunku pod kątem większym niż $\approx \frac{1}{11}$ kąta wznoszenia dna.

### 1.2. Macierz Spływu w Przestrzeni Potencjału

W ujęciu dyskretnym (siatka $N$ węzłów) budujemy macierz spływu $\mathbf{M}(\Phi)$ dokładnie tak jak dla rzek klasycznych, zastępując różnicę wysokości $z_i - z_j$ różnicą potencjałów $\Phi_i - \Phi_j$:

$$
S_{ij}^{(\Phi)} = \frac{\Phi_i - \Phi_j}{d_{ij}}, \qquad \mathbf{Q} = (\mathbf{I} - \mathbf{M}(\Phi)^T)^{-1} \mathbf{q}_{\text{src}}
$$

## 2. Rzeki Nadlodowcowe (Supraglacial Drainage)

Na powierzchni lodowca woda płynie w korytach otwartych ($p_w = p_{\text{atm}} \approx 0$), więc $\Phi = \rho_w g z_s$ i spływ odbywa się zgodnie z $-\nabla z_s$.

### 2.1. Bilans Źródeł Wody (Ablacja)

Lokalne źródło wody $q_{\text{sup}}$ $[\text{m/s}]$ pochodzi z topnienia powierzchniowego (ablacji), opisanego bilansem energetycznym lub uproszczonym modelem stopniodni (PDD):

$$
\dot{m}_{\text{surf}} = \frac{1}{\rho_i L_f} \max\left(0, (1 - \alpha_s) R_{\text{sw}} + R_{\text{lw,net}} + H_s + H_l \right)
$$

gdzie $L_f \approx 3.34 \times 10^5\ \text{J/kg}$ to ciepło topnienia lodu, $\alpha_s$ to albedo, $R_{\text{sw}}, R_{\text{lw,net}}$ to bilans promieniowania, a $H_s, H_l$ to strumienie ciepła jawnego i utajonego.

### 2.2. Erozja Termiczna Koryta (Wcinanie w Lód)

W przeciwieństwie do erozji mechanicznej skał, rzeka nadlodowcowa wcina się w lód poprzez **rozpraszanie energii potencjalnej na ciepło (tarcie lepkie)** oraz konwekcyjny transfer ciepła z wody o temperaturze $T_w > 0^\circ\text{C}$. Tempo wcinania dna koryta $z_c$ wynosi:

$$
\frac{\partial z_c}{\partial t} = -\dot{m}_{\text{surf}} - \dot{m}_{\text{inc}}
$$

gdzie tempo erozji termicznej $\dot{m}_{\text{inc}}$ jest proporcjonalne do iloczynu naprężenia ścinającego $\tau_b$ i prędkości nurtu $v$ (mocy strumienia):

$$
\dot{m}_{\text{inc}} = \frac{\tau_b v}{\rho_i L_f} = \frac{\rho_w g R_h S v}{\rho_i L_f}
$$

Rzeka nadlodowcowa utrzymuje się jako wyraźny kanion lodowy wtedy i tylko wtedy, gdy tempo wcinania przewyższa tempo ogólnego obniżania się powierzchni lodowca ($\dot{m}_{\text{inc}} > \dot{m}_{\text{surf}}$).

### 2.3. Hydrofrakcjonowanie i Studnie Lodowcowe (Moulins)

Rzeki nadlodowcowe rzadko docierają do czoła lodowca. Zwykle wpadają do szczelin i jezior nadlodowcowych, inicjując **hydrofrakcjonowanie** (propagację szczeliny w głąb lodu pod ciężarem słupa wody). Zgodnie z liniową mechaniką pękania (LEFM), szczelina o głębokości $d$ wypełniona wodą do wysokości $h_w$ propaguje w dół, gdy współczynnik intensywności naprężeń $K_I$ przekroczy odporność lodu na pękanie $K_{Ic} \approx 0.1 - 0.4\ \text{MPa}\cdot\text{m}^{1/2}$:

$$
K_I = 1.12 \left( \sigma_{xx} - \rho_i g d + \rho_w g h_w \right) \sqrt{\pi d} > K_{Ic}
$$

gdzie $\sigma_{xx}$ to rozciągające naprężenie tektoniczne (rozrywające) w lodowcu. Ponieważ $\rho_w > \rho_i$, pełna wody szczelina ($h_w \approx d$) generuje dodatnie naprężenie netto $(\rho_w - \rho_i) g d$, które rośnie z głębokością, pozwalając rzece przebić nawet kilometrową warstwę lodu aż do podłoża. W grafie spływu studnia (moulin) działa jako **węzeł transferowy** łączący warstwę nadlodowcową ze śród- i podlodowcową.

## 3. Rzeki Śródlodowcowe (Englacial Drainage)

Wewnątrz bryły lodu rzeki przyjmują postać trójwymiarowych tuneli i korytarzy ciśnieniowych.

### 3.1. Mechanizm „Cut-and-Closure”

Głębokie kaniony nadlodowcowe mogą zostać odcięte od powierzchni przez plastyczne pełzanie ścian bocznych lodu ku sobie. Prędkość odkształcenia lodu opisuje **prawo pełzania Glena**:

$$
\dot{\epsilon}_{ij} = A_{\text{Glen}}(T) \, \tau_e^{n-1} \tau_{ij}
$$

gdzie $n \approx 3$, $\tau_e$ to efektywne naprężenie dewiatorowe, a $A_{\text{Glen}}(T)$ to parametr zależny od temperatury lodu (zależność Arrheniusa). Gdy górna część kanionu ulegnie zaciśnięciu, a woda nadal płynie dnem, powstaje rzeka śródlodowcowa.

### 3.2. Geometria 3D w Polu Potencjału

W izotropowym, przepuszczalnym lodzie tunel śródlodowcowy podąża prostopadle do powierzchni ekwipotencjalnych $\Phi(x,y,z) = \text{const}$:

$$
\mathbf{t}_{\text{eng}} = -\frac{\nabla_{3D} \Phi}{\Vert \nabla_{3D} \Phi \Vert_2}
$$

W praktyce korytarze śródlodowcowe są silnie kontrolowane przez anizotropię strukturalną lodu (płaszczyzny ścinania, stare szczeliny), co w ujęciu macierzowym modeluje się poprzez tensor przewodności hydraulicznej $\mathbf{K}_{\text{eng}}$:

$$
\mathbf{q}_{\text{eng}} = -\mathbf{K}_{\text{eng}} \nabla_{3D} \Phi
$$

## 4. Rzeki Podlodowcowe (Subglacial Drainage)

Na styku lodu i skały ($z = z_b$) współistnieją dwa fundamentalnie różne, konkurujące ze sobą systemy hydrologiczne: **system skanalizowany (kanały R)** oraz **system rozproszony (kawerny i warstwa wodna)**.

### 4.1. Kanały Röthlisbergera (Kanały R)

Są to półkoliste tunele wytopione w spągu lodu. Ewolucja pola przekroju poprzecznego kanału $S_c(s, t)$ $[\text{m}^2]$ wzdłuż współrzędnej $s$ jest wynikiem walki dwóch procesów: **topnienia ścian przez tarcie wody** oraz **zaciskania tunelu przez pełzanie lodu pod ciężarem lodowca**:

$$
\frac{\partial S_c}{\partial t} = \underbrace{\frac{\Xi - \Pi}{\rho_i L_f}}_{\text{Topnienie (otwieranie)}} - \underbrace{K_c S_c N^n}_{\text{Pełzanie (zamykanie)}}
$$

gdzie:

* **Dysypacja lepkiego tarcia** $\Xi$:
  

  $$
  \Xi = \left\vert Q \frac{\partial \Phi}{\partial s} \right\vert
  $$

* **Poprawka na zmianę temperatury topnienia pod ciśnieniem** (efekt Clausiusa-Clapeyrona) $\Pi$:
  

  $$
  \Pi = -c_t c_w \rho_w Q \frac{\partial p_w}{\partial s}
  $$

  (gdzie $c_t \approx 7.5 \times 10^{-8}\ \text{K/Pa}$, $c_w \approx 4180\ \text{J/(kg}\cdot\text{K)}$ — część ciepła tarcia musi ogrzać wodę, by nie zamarzła przy spadku ciśnienia; jeśli woda płynie ostro pod górę, $\Pi > \Xi$ i kanał zamarza, tzw. *supercooling*).

* **Stała pełzania Nye'a** $K_c$:
  

  $$
  K_c = 2 A_{\text{Glen}} n^{-n}
  $$

Przepływ turbulentny w kanale opisuje równanie Darcy'ego-Weisbacha (lub Manninga):

$$
Q = -k_c S_c^{\alpha} \left\vert \frac{\partial \Phi}{\partial s} \right\vert^{\beta - 2} \frac{\partial \Phi}{\partial s}
$$

gdzie dla przepływu w pełni turbulentnego w półkolu $\alpha = 5/4$, $\beta = 3/2$, a $k_c$ to przewodność kanału zależna od szorstkości ścian lodu.

#### Paradoks Stabilności Kanałów R (Dlaczego tworzą drzewa?)

W stanie równowagi dynamicznej ($\frac{\partial S_c}{\partial t} = 0$, pomijając $\Pi$) otrzymujemy fundamentalną relację między ciśnieniem efektywnym $N$ a przepływem $Q$:

$$
N \propto Q^{\frac{1}{n\alpha}} \left\vert \frac{\partial \Phi}{\partial s} \right\vert^{\dots} \implies \frac{\partial p_w}{\partial Q} < 0
$$

**Wniosek algebraiczny:** Większy kanał (większe $Q$) utrzymuje **niższe ciśnienie wody $p_w$** (wyższe $N$). Powoduje to zasysanie wody z mniejszych sąsiednich kanałów. Skutkiem jest niestabilność prowadząca do powstania **drzewiastej (dendrytycznej) sieci rzecznej** z kilkoma potężnymi arteriami głównymi.

### 4.2. System Rozproszony (Połączone Kawerny — Linked Cavities)

Między głównymi rzekami podlodowcowymi woda płynie cienką warstwą (ang. *sheet*) o średniej grubości $h(x,y,t)$ przez system kawern tworzących się za nierównościami skał podczas ślizgania się lodowca z prędkością $u_b$. Równanie ewolucji grubości warstwy $h$ wynosi:

$$
\frac{\partial h}{\partial t} = \underbrace{u_b \frac{h_r - h}{l_r}}_{\text{Otwieranie (ślizg nad skałą)}} - \underbrace{A_s h N^n}_{\text{Zamykanie (pełzanie)}}
$$

gdzie $h_r$ i $l_r$ to typowa wysokość i rozstaw nierówności podłoża skalnego. Przepływ rozproszony $\mathbf{q}_s$ wyraża się analogicznie:

$$
\mathbf{q}_s = -k_s h^{\alpha_s} \Vert \nabla \Phi \Vert^{\beta_s - 2} \nabla \Phi
$$

W przeciwieństwie do kanałów R, w systemie rozproszonym wzrost przepływu $q_s$ wymaga wzrostu $h$, co w stanie równowagi wymusza **wzrost ciśnienia wody $p_w$** ($\frac{\partial p_w}{\partial q_s} > 0$). System ten nie tworzy drzew — jest stabilny przestrzennie i rozlewa się szeroko pod całym lodowcem, smarując go i przyspieszając jego ruch.

## 5. Sprzężona Algebra Wielowarstwowa (Model GlaDS / Graf 3-Warstwowy)

Pełna symulacja hydrologii lodowca (np. model *Glacier Drainage System* — GlaDS) łączy wszystkie trzy warstwy w jeden układ równań zachowania masy na dyskretnym grafie $G = (V, E)$, gdzie:

* **Węzły $V = V_{\text{sup}} \cup V_{\text{eng}} \cup V_{\text{sub}}$** przechowują wartości potencjału $\Phi_i$ oraz grubości warstwy rozproszonej $h_i$.

* **Krawędzie $E = E_{\text{sup}} \cup E_{\text{moulin}} \cup E_{\text{R-chan}}$** przechowują przekroje kanałów $S_e$ i przepływy $Q_e$.

### 5.1. Równanie Ciągłości Masy w Warstwie Podlodowcowej

Dla każdego węzła podlodowcowego (elementu skończonego) zmiana objętości zmagazynowanej wody równa się bilansowi przepływów z warstwy rozproszonej, kanałów R oraz dopływu ze studni (moulins) $M_{\text{in}}$ i topnienia geotermalnego $m_b$:

$$
\frac{\partial h}{\partial t} + \nabla \cdot \mathbf{q}_s + \sum_{e \in \mathcal{E}(i)} \left( \frac{\partial S_e}{\partial t} + \frac{\partial Q_e}{\partial s} \right) \delta_e = m_b + M_{\text{in}} + \frac{\Xi - \Pi}{\rho_w L_f}
$$

### 5.2. Schemat Przejścia Fazowego (Kanał vs Warstwa)

Kluczowym zjawiskiem w algebrze rzek lodowcowych jest sezonowe **przełączanie się** systemu podlodowcowego:

1. **Zima / Wczesna wiosna ($M_{\text{in}} \approx 0$):** Dominuje człon zamykający $-K_c S_c N^n$. Kanały R ulegają zaciśnięciu ($S_c \to 0$). Woda płynie powoli w systemie rozproszonym pod wysokim ciśnieniem $p_w \approx p_i$.

2. **Lato (duże $M_{\text{in}}$ z rzek nadlodowcowych):** Gwałtowny dopływ wody przez studnie zwiększa $\vert \nabla \Phi \vert$ i $Q$. Człon topnienia $\frac{\Xi}{\rho_i L_f}$ przewyższa pełzanie lodu. Następuje niestabilność i szybki wykładniczy wzrost przekroju kanałów $S_c$. Powstaje wydajna sieć rzek podlodowcowych, ciśnienie wody $p_w$ spada, a lodowiec hamuje.