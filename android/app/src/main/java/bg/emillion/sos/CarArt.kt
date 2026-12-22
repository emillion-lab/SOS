package bg.emillion.sos

import kotlin.math.cos
import kotlin.math.sin

/**
 * Рисува колата отстрани по марка, модел и година — без снимки, без мрежа и без лога на марки.
 * Формата идва от каросерията, пропорциите от истинските дължина и височина, а фаровете,
 * прозорците и джантите от годината. Това е разпознаваем силует, не точно копие.
 * Чист Kotlin (без Android), за да се проверява и извън телефона.
 */
enum class Body(val bg: String, val en: String) {
    CITY("малка", "city car"), HATCH("хечбек", "hatchback"), SEDAN("седан", "sedan"), FAST("фастбек", "fastback"),
    WAGON("комби", "estate"), SUV("джип", "SUV"), MPV("ван", "MPV"), VAN("товарен ван", "van"),
}

data class CarModel(val brand: String, val name: String, val body: Body, val len: Int, val h: Int, val ev: Boolean) {
    /** Това се праща по мрежата вместо свободен текст: получателят търси в своя списък. */
    val id = (brand + "-" + name).lowercase().replace("š", "s").replace("ë", "e").replace("é", "e").replace("+", "-plus").replace(Regex("[^a-z0-9]+"), "-").trim('-')
    val title get() = "$brand $name"
}

data class CarColor(val id: String, val bg: String, val en: String, val rgb: Int)

data class Car(val model: CarModel, val year: Int, val color: CarColor) {
    fun label(bul: Boolean) = "${if (model.brand == "Друга") (if (bul) model.body.bg else model.body.en) else model.title} $year · ${if (bul) color.bg else color.en}"
}

/** Една фигура: d = команди M/L/C/Z с числа; fill или stroke (ARGB; 0 = няма). */
class Shape(val d: List<Any>, val fill: Int = 0, val stroke: Int = 0, val width: Float = 0f)

object CarArt {
    const val W = 240f
    const val H = 110f
    private const val GROUND = 96f
    private const val U = 44f // единици на метър

    val colors = listOf(
        CarColor("taxi", "жълта (такси)", "yellow (taxi)", 0xFFFFC400.toInt()),
        CarColor("white", "бяла", "white", 0xFFF4F5F7.toInt()),
        CarColor("black", "черна", "black", 0xFF25282D.toInt()),
        CarColor("grey", "сива", "grey", 0xFF7D858E.toInt()),
        CarColor("silver", "сребриста", "silver", 0xFFC3C9CF.toInt()),
        CarColor("blue", "синя", "blue", 0xFF1F5FBF.toInt()),
        CarColor("red", "червена", "red", 0xFFC91F2B.toInt()),
        CarColor("green", "зелена", "green", 0xFF2C7A4B.toInt()),
        CarColor("brown", "кафява", "brown", 0xFF6F4E37.toInt()),
    )

    // марка|модел|каросерия|дължина мм|височина мм|e = електрическа. Подбрано по регистъра на такситата в София.
    private const val DATA = """
Audi|A4|SEDAN|4760|1430
Audi|A6|SEDAN|4940|1457
BMW|3|SEDAN|4710|1440
BMW|5|SEDAN|4960|1480
BMW|i5|SEDAN|5060|1515|e
Chevrolet|Aveo|HATCH|3980|1500
Chevrolet|Aveo Sedan|SEDAN|4310|1505
Chevrolet|Cruze|SEDAN|4597|1477
Chevrolet|Kalos|HATCH|3880|1495
Chevrolet|Lacetti|SEDAN|4515|1445
Chevrolet|Matiz|CITY|3495|1500
Chevrolet|Nubira|WAGON|4580|1460
Chevrolet|Orlando|MPV|4652|1633
Chevrolet|Spark|CITY|3640|1522
Citroën|Berlingo|VAN|4400|1810
Citroën|C-Elysée|SEDAN|4427|1466
Citroën|C3|HATCH|3990|1475
Citroën|C3 Picasso|MPV|4078|1624
Citroën|C4|HATCH|4329|1489
Dacia|Dokker|VAN|4363|1814
Dacia|Duster|SUV|4340|1630
Dacia|Jogger|WAGON|4547|1632
Dacia|Lodgy|MPV|4498|1682
Dacia|Logan|SEDAN|4350|1517
Dacia|Logan MCV|WAGON|4492|1550
Dacia|Sandero|HATCH|4070|1520
Dacia|Solenza|SEDAN|4080|1410
Daewoo|Kalos|HATCH|3880|1495
Daewoo|Lanos|SEDAN|4237|1432
Daewoo|Matiz|CITY|3495|1485
Fiat|500L|MPV|4147|1665
Fiat|Bravo|HATCH|4336|1498
Fiat|Croma|WAGON|4756|1597
Fiat|Linea|SEDAN|4560|1494
Fiat|Multipla|MPV|4089|1670
Fiat|Panda|CITY|3653|1551
Fiat|Punto|HATCH|4065|1490
Fiat|Qubo|VAN|3959|1735
Fiat|Stilo|HATCH|4253|1475
Fiat|Tipo|SEDAN|4532|1497
Fiat|Tipo Hatchback|HATCH|4368|1495
Fiat|Tipo SW|WAGON|4571|1514
Ford|B-Max|MPV|4077|1604
Ford|C-Max|MPV|4380|1626
Ford|Fiesta|HATCH|3990|1481
Ford|Focus|HATCH|4360|1480
Ford|Focus SW|WAGON|4560|1505
Ford|Ka+|CITY|3929|1524
Ford|Mondeo|SEDAN|4871|1482
Great Wall|Voleex C10|HATCH|4032|1552
Great Wall|Voleex C30|SEDAN|4452|1480
Honda|Civic|HATCH|4370|1450
Hyundai|Accent|SEDAN|4280|1470
Hyundai|Atos|CITY|3565|1570
Hyundai|Avante|SEDAN|4570|1450
Hyundai|Elantra|SEDAN|4570|1450
Hyundai|Getz|HATCH|3825|1490
Hyundai|Grandeur|SEDAN|4930|1470
Hyundai|i10|CITY|3665|1500
Hyundai|i20|HATCH|4040|1470
Hyundai|i30|HATCH|4340|1455
Hyundai|i30 CW|WAGON|4585|1465
Hyundai|i40|SEDAN|4745|1470
Hyundai|Ioniq|FAST|4470|1450
Hyundai|Ioniq 5|SUV|4635|1605|e
Hyundai|Ioniq 6|FAST|4855|1495|e
Hyundai|ix20|MPV|4120|1600
Hyundai|Kona|SUV|4205|1565
Hyundai|Kona Electric|SUV|4205|1570|e
Hyundai|Matrix|MPV|4025|1635
Hyundai|Sonata|SEDAN|4855|1470
Kia|Carens|MPV|4525|1610
Kia|Ceed|HATCH|4310|1447
Kia|Ceed SW|WAGON|4600|1465
Kia|Cerato|SEDAN|4560|1460
Kia|EV3|SUV|4300|1560|e
Kia|EV6|SUV|4680|1550|e
Kia|Forte|SEDAN|4560|1435
Kia|K5|FAST|4905|1445
Kia|K7|SEDAN|4970|1470
Kia|K8|FAST|5015|1455
Kia|Magentis|SEDAN|4735|1480
Kia|Niro|SUV|4355|1545
Kia|Niro EV|SUV|4420|1570|e
Kia|Optima|SEDAN|4845|1455
Kia|Picanto|CITY|3595|1485
Kia|ProCeed|WAGON|4605|1422
Kia|Rio|HATCH|4065|1450
Kia|Rio Sedan|SEDAN|4370|1455
Kia|Soul|MPV|4140|1600
Kia|Stonic|SUV|4140|1520
Kia|XCeed|SUV|4395|1495
Lada|2107|SEDAN|4145|1440
Lada|Granta|SEDAN|4260|1500
Mercedes|B|MPV|4393|1557
Mercedes|C|SEDAN|4686|1442
Mercedes|E|SEDAN|4923|1468
Mercedes|EQB|SUV|4684|1667|e
Mercedes|EQE|FAST|4946|1512|e
Mercedes|S|SEDAN|5179|1503
Mercedes|V|VAN|5140|1910
Mitsubishi|Colt|HATCH|3870|1550
Mitsubishi|Lancer|SEDAN|4570|1490
Nissan|Leaf|HATCH|4490|1530|e
Opel|Astra|HATCH|4370|1485
Opel|Astra Sedan|SEDAN|4658|1500
Opel|Astra Sports Tourer|WAGON|4702|1510
Opel|Combo|VAN|4390|1845
Opel|Corsa|HATCH|4021|1481
Opel|Insignia|FAST|4842|1498
Opel|Meriva|MPV|4288|1615
Opel|Mokka|SUV|4275|1658
Opel|Vectra|SEDAN|4596|1460
Opel|Zafira|MPV|4467|1635
Opel|Zafira Tourer|MPV|4658|1685
Peugeot|208|HATCH|3973|1460
Peugeot|301|SEDAN|4442|1466
Peugeot|308|HATCH|4253|1457
Renault|Clio|HATCH|4050|1448
Renault|Megane|HATCH|4359|1447
Renault|Scenic|MPV|4344|1678
Renault|Zoe|HATCH|4087|1562|e
Seat|Altea XL|MPV|4467|1581
Seat|Ibiza|HATCH|4059|1444
Seat|Ibiza ST|WAGON|4227|1445
Seat|Leon|HATCH|4282|1456
Seat|Leon ST|WAGON|4549|1454
Škoda|Fabia|HATCH|3992|1467
Škoda|Fabia Combi|WAGON|4257|1467
Škoda|Octavia|FAST|4689|1470
Škoda|Octavia Combi|WAGON|4689|1468
Škoda|Rapid|FAST|4483|1461
Škoda|Roomster|MPV|4205|1607
Škoda|Scala|HATCH|4362|1471
Škoda|Superb|FAST|4869|1469
Suzuki|Liana|SEDAN|4350|1550
Suzuki|Swace|WAGON|4655|1460
Tesla|Model 3|FAST|4694|1443|e
Tesla|Model S|FAST|4970|1445|e
Tesla|Model X|SUV|5036|1684|e
Tesla|Model Y|SUV|4751|1624|e
Toyota|Auris|HATCH|4330|1475
Toyota|Auris Touring|WAGON|4595|1485
Toyota|Camry|SEDAN|4885|1445
Toyota|C-HR|SUV|4360|1555
Toyota|Corolla|SEDAN|4630|1435
Toyota|Corolla Hatchback|HATCH|4370|1435
Toyota|Corolla Touring|WAGON|4650|1435
Toyota|Prius|FAST|4540|1470
Toyota|Prius+|MPV|4645|1575
Toyota|RAV4|SUV|4600|1685
Volkswagen|Caddy|VAN|4500|1820
Volkswagen|Golf|HATCH|4284|1456
Volkswagen|Golf Variant|WAGON|4562|1481
Volkswagen|ID.3|HATCH|4261|1568|e
Volkswagen|ID.4|SUV|4584|1640|e
Volkswagen|Jetta|SEDAN|4644|1482
Volkswagen|Passat|SEDAN|4767|1456
Volkswagen|Passat Variant|WAGON|4767|1477
Volkswagen|Polo|HATCH|4074|1461
Volkswagen|Touran|MPV|4527|1659
"""

    /** За кола извън списъка: само каросерията. */
    private val generic = listOf(
        Triple(Body.CITY, 3600, 1500), Triple(Body.HATCH, 4250, 1470), Triple(Body.SEDAN, 4650, 1460), Triple(Body.FAST, 4750, 1450),
        Triple(Body.WAGON, 4600, 1480), Triple(Body.SUV, 4500, 1640), Triple(Body.MPV, 4450, 1640), Triple(Body.VAN, 4450, 1820),
    ).map { (b, l, h) -> CarModel("Друга", b.name, b, l, h, false) }

    val models: List<CarModel> = DATA.trim().lines().map { row ->
        val p = row.split("|")
        CarModel(p[0], p[1], Body.valueOf(p[2]), p[3].toInt(), p[4].toInt(), p.size > 5)
    }
    val brands: List<String> = models.map { it.brand }.distinct()
    fun of(brand: String): List<CarModel> = models.filter { it.brand == brand }
    val others: List<CarModel> get() = generic

    private val byId = (models + generic).associateBy { if (it.brand == "Друга") "other-" + it.name.lowercase() else it.id }
    fun idOf(m: CarModel) = if (m.brand == "Друга") "other-" + m.name.lowercase() else m.id

    /** Непознато от сървъра → null, тоест просто не се показва. */
    fun parse(id: String?, year: Int, color: String?): Car? {
        val m = byId[id ?: return null] ?: return null
        val c = colors.firstOrNull { it.id == color } ?: return null
        return if (year in 1980..2100) Car(m, year, c) else null
    }

    // ---------- форма ----------
    /** Точки в метри: x от предницата, y от земята. */
    private class P(
        val cowl: Double, val cowlY: Double, val roofF: Double, val roofR: Double, val base: Double, val baseY: Double,
        val end: Double, val endY: Double, val hoodY: Double, val clear: Double, val wf: Double, val wr: Double, val wheel: Double, val len: Double, val h: Double,
    )
    private fun proto(b: Body) = when (b) {
        Body.CITY -> P(.80, 1.02, 1.42, 2.95, 3.44, 1.02, 3.55, .92, .80, .17, .66, 3.02, .29, 3.6, 1.50)
        Body.HATCH -> P(1.12, .99, 1.86, 3.28, 4.02, 1.03, 4.16, .90, .76, .16, .86, 3.46, .32, 4.25, 1.47)
        Body.SEDAN -> P(1.28, .98, 2.05, 3.00, 3.92, 1.06, 4.55, 1.00, .74, .16, .92, 3.66, .325, 4.65, 1.46)
        Body.FAST -> P(1.28, .96, 2.08, 2.95, 4.35, 1.05, 4.66, .98, .72, .15, .92, 3.76, .335, 4.75, 1.45)
        Body.WAGON -> P(1.22, .99, 1.98, 3.82, 4.40, 1.05, 4.52, .92, .75, .16, .90, 3.58, .325, 4.6, 1.48)
        Body.SUV -> P(1.18, 1.10, 1.86, 3.46, 4.24, 1.16, 4.41, 1.00, .90, .22, .88, 3.58, .36, 4.5, 1.64)
        Body.MPV -> P(.98, 1.08, 1.86, 3.72, 4.27, 1.12, 4.38, .95, .82, .17, .88, 3.55, .325, 4.45, 1.64)
        Body.VAN -> P(1.00, 1.14, 1.66, 4.12, 4.33, 1.15, 4.39, .95, .86, .18, .88, 3.55, .33, 4.45, 1.82)
    }

    private fun mix(c: Int, t: Int, k: Double): Int {
        fun ch(s: Int) = (((c shr s) and 255) * (1 - k) + ((t shr s) and 255) * k).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    fun draw(car: Car): List<Shape> {
        val m = car.model
        val p = proto(m.body)
        val sx = m.len / 1000.0 / p.len
        val sy = m.h / 1000.0 / p.h
        val left = (W - m.len / 1000.0 * U) / 2
        fun X(x: Double) = (left + x * sx * U).toFloat()
        fun Y(y: Double) = (GROUND - y * sy * U).toFloat()
        val old = car.year < 2008
        val new = car.year >= 2019
        val paint = car.color.rgb
        val dark = mix(paint, 0xFF000000.toInt(), .30)
        val line = mix(paint, 0xFF000000.toInt(), .45)
        val light = mix(paint, 0xFFFFFFFF.toInt(), .45)
        val glass = 0xFF1B2733.toInt()
        val black = 0xFF15171A.toInt()
        val out = ArrayList<Shape>()

        val r = p.wheel * U * (if (old) .95 else if (new) 1.06 else 1.0)
        val wy = GROUND - r
        val ar = r + 2.6
        val wx = listOf(left + p.wf * sx * U, left + p.wr * sx * U)
        val sill = Y(p.clear)
        val k = if (old) .35 else .75 // колко са заоблени ъглите

        // сянка
        out += Shape(ellipse(W / 2.0, GROUND + 1.0, m.len / 1000.0 * U / 2 + 3, 3.2), fill = 0x40000000)

        // купе
        val L = p.len
        val body = ArrayList<Any>()
        body.addAll(listOf("M", X(.10), sill))
        body.addAll(listOf("C", X(.02), sill, X(0.0), Y(p.clear + .12), X(0.0), Y(p.clear + .22)))
        body.addAll(listOf("L", X(.01), Y(p.hoodY - .16)))
        body.addAll(listOf("C", X(.03), Y(p.hoodY - .02), X(.12), Y(p.hoodY + .03), X(.26), Y(p.hoodY + .07 * k)))
        body.addAll(listOf("C", X(.26 + (p.cowl - .26) * .4), Y(p.hoodY + (p.cowlY - p.hoodY) * (.45 + .3 * k)), X(p.cowl - .2), Y(p.cowlY - .03), X(p.cowl), Y(p.cowlY)))
        body.addAll(listOf("C", X(p.cowl + (p.roofF - p.cowl) * .5), Y(p.cowlY + (p.h - p.cowlY) * .60), X(p.roofF - .28 * k - .05), Y(p.h - .03), X(p.roofF + .1), Y(p.h - .008)))
        val drop = when (m.body) { Body.FAST -> .05; Body.SEDAN -> .035; Body.HATCH, Body.CITY -> .05; Body.SUV -> .05; else -> .03 }
        body.addAll(listOf("C", X(p.roofF + (p.roofR - p.roofF) * .4), Y(p.h + .005), X(p.roofR - .3), Y(p.h - drop * .4), X(p.roofR), Y(p.h - drop)))
        body.addAll(listOf("C", X(p.roofR + (p.base - p.roofR) * .45), Y(p.h - drop - (p.h - p.baseY) * .16), X(p.base - (p.base - p.roofR) * .22), Y(p.baseY + (p.h - p.baseY) * .30), X(p.base), Y(p.baseY)))
        body.addAll(listOf("C", X(p.base + (p.end - p.base) * .5), Y(p.baseY - .01), X(p.end - .05), Y(p.endY + .03), X(p.end), Y(p.endY - .02)))
        body.addAll(listOf("L", X(L), Y(p.endY - .34)))
        body.addAll(listOf("L", X(L), Y(p.clear + .22)))
        body.addAll(listOf("C", X(L), Y(p.clear + .06), X(L - .06), sill, X(L - .16), sill))
        for (cx in wx.reversed()) body.addAll(archTo(cx, wy, ar, sill.toDouble()))
        body.add("Z")
        out += Shape(body, fill = paint)

        // по-тъмен праг отдолу
        val low = Y(p.clear + .16)
        val skirt = ArrayList<Any>()
        val xs = listOf(left + .05 * U, wx[0] - ar, wx[0] + ar, wx[1] - ar, wx[1] + ar, left + m.len / 1000.0 * U - .08 * U)
        for (i in 0 until 3) {
            val a = xs[i * 2].toFloat(); val b = xs[i * 2 + 1].toFloat()
            if (b > a) skirt.addAll(listOf("M", a, low, "L", b, low, "L", b, sill, "L", a + 1.5f, sill, "Z"))
        }
        out += Shape(skirt, fill = if (m.body == Body.SUV) 0xFF2A2D31.toInt() else dark)
        for (cx in wx) out += Shape(ellipse(cx, wy, ar, ar), fill = black) // калници

        // прозорци
        val sillY = p.cowlY + .03
        val g0 = p.cowl + .14
        val gR = p.base - (if (m.body == Body.SEDAN) .16 else if (m.body == Body.FAST) .42 else .13)
        val top = p.h - .085
        val gl = ArrayList<Any>()
        gl.addAll(listOf("M", X(g0), Y(sillY)))
        gl.addAll(listOf("C", X(g0 + (p.roofF - p.cowl) * .48), Y(sillY + (top - sillY) * .62), X(p.roofF - .12 * k), Y(top - .02), X(p.roofF + .16), Y(top)))
        gl.addAll(listOf("C", X(p.roofF + (p.roofR - p.roofF) * .5), Y(top + .01), X(p.roofR - .3), Y(top - drop * .5), X(p.roofR - .06), Y(top - drop)))
        gl.addAll(listOf("C", X(p.roofR + (gR - p.roofR) * .45), Y(top - drop - (top - sillY) * .16), X(gR - (gR - p.roofR) * .2), Y(p.baseY + (top - p.baseY) * .32), X(gR), Y(p.baseY + .05)))
        gl.add("Z")
        out += Shape(gl, fill = glass)
        // отблясък
        out += Shape(listOf("M", X(p.roofF + .22), Y(top - .03), "L", X(p.roofF + .46), Y(top - .03), "L", X(p.roofF + .10), Y(sillY + .03), "L", X(p.roofF - .14), Y(sillY + .03), "Z"), fill = 0x30FFFFFF)

        // колони и врати
        val mid = (p.wf + p.wr) / 2 - .02
        val rear = when (m.body) { Body.SEDAN, Body.FAST -> p.wr - .30; Body.CITY, Body.HATCH -> p.wr - .26; else -> p.wr - .34 }
        fun pillar(x: Double, lean: Double, w: Float) = Shape(listOf("M", X(x), Y(sillY), "L", X(x + lean * .8), Y(p.h - .15)), stroke = if (new && w < 4f) black else paint, width = w)
        out += pillar(mid, .06, 2.6f)
        if (rear + .1 < gR) out += pillar(rear + .02, if (m.body == Body.FAST || m.body == Body.SEDAN) -.14 else .06, 2.8f)
        val doorLow = p.clear + .20
        val front = p.cowl + .20
        out += Shape(listOf("M", X(front), Y(sillY - .02), "C", X(front - .04), Y(.7), X(front - .02), Y(.45), X(front + .06), Y(doorLow), "L", X(rear - .26), Y(doorLow), "M", X(mid), Y(sillY - .02), "L", X(mid), Y(doorLow),
            "M", X(rear), Y(sillY - .02), "C", X(rear), Y(.75), X(rear - .06), Y(.62), X(rear - .26), Y(doorLow)), stroke = line, width = .9f)
        // линия по рамото
        val shoulder = sillY - .13
        out += Shape(listOf("M", X(.42), Y(p.hoodY - .02), "C", X(1.2), Y(shoulder), X(2.2), Y(shoulder), X(p.end - .22), Y(p.endY - .06)), stroke = light, width = if (old) .8f else 1.2f)
        // дръжки
        for (x in listOf(mid - .28, rear - .30)) out += Shape(listOf("M", X(x), Y(shoulder - .035), "L", X(x + .17), Y(shoulder - .035)), stroke = line, width = 1.7f)
        // огледало
        out += Shape(ellipse(X(p.cowl + .32).toDouble(), Y(sillY + .05).toDouble(), 3.6, 2.4), fill = dark)

        // светлини
        val hy = p.hoodY - .05
        if (new) {
            out += Shape(listOf("M", X(.03), Y(hy + .01), "L", X(.40), Y(hy + .075), "L", X(.34), Y(hy + .01), "L", X(.04), Y(hy - .05), "Z"), fill = 0xFFFDFDFD.toInt())
            out += Shape(listOf("M", X(p.end - .30), Y(p.endY - .06), "L", X(p.end + .03), Y(p.endY - .09), "L", X(p.end + .04), Y(p.endY - .15), "L", X(p.end - .18), Y(p.endY - .12), "Z"), fill = 0xFFE3132B.toInt())
        } else if (old) {
            out += Shape(listOf("M", X(.03), Y(hy), "L", X(.27), Y(hy + .05), "L", X(.25), Y(hy - .13), "L", X(.02), Y(hy - .15), "Z"), fill = 0xFFEAF1F6.toInt())
            out += Shape(listOf("M", X(.25), Y(hy + .045), "L", X(.32), Y(hy + .05), "L", X(.30), Y(hy - .12), "L", X(.24), Y(hy - .13), "Z"), fill = 0xFFFF8A00.toInt())
            out += Shape(listOf("M", X(p.end - .12), Y(p.endY - .04), "L", X(p.end + .01), Y(p.endY - .04), "L", X(p.end + .06), Y(p.endY - .30), "L", X(p.end - .10), Y(p.endY - .30), "Z"), fill = 0xFFC9142A.toInt())
        } else {
            out += Shape(listOf("M", X(.03), Y(hy - .02), "C", X(.15), Y(hy + .04), X(.35), Y(hy + .08), X(.52), Y(hy + .10), "C", X(.44), Y(hy - .02), X(.25), Y(hy - .10), X(.03), Y(hy - .12), "Z"), fill = 0xFFEAF1F6.toInt())
            out += Shape(listOf("M", X(p.end - .26), Y(p.endY - .05), "C", X(p.end - .12), Y(p.endY - .03), X(p.end - .05), Y(p.endY - .04), X(p.end + .01), Y(p.endY - .06), "L", X(p.end + .05), Y(p.endY - .24), "C", X(p.end - .08), Y(p.endY - .24), X(p.end - .2), Y(p.endY - .18), X(p.end - .26), Y(p.endY - .05), "Z"), fill = 0xFFD6162B.toInt())
        }
        // въздухозаборник: електрическите нямат
        if (!m.ev) out += Shape(listOf("M", X(.01), Y(p.clear + .30), "L", X(.13), Y(p.clear + .28), "L", X(.13), Y(p.clear + .16), "L", X(.02), Y(p.clear + .16), "Z"), fill = black)

        // колела
        for (cx in wx) wheel(out, cx, wy, r, old, new, m.ev)

        // табела на таксито
        if (car.color.id == "taxi") {
            val tx = X(p.roofF + .42).toDouble(); val ty = Y(p.h).toDouble()
            out += Shape(listOf("M", (tx - 9).toFloat(), (ty + .6).toFloat(), "L", (tx - 7.5).toFloat(), (ty - 5.5).toFloat(), "L", (tx + 7.5).toFloat(), (ty - 5.5).toFloat(), "L", (tx + 9).toFloat(), (ty + .6).toFloat(), "Z"), fill = black)
            for (i in 0 until 6) out += Shape(rect(tx - 6 + i * 2, ty - 4.2 + (i % 2) * 1.7, 2.0, 1.7), fill = paint)
        }
        return out
    }

    private fun wheel(out: MutableList<Shape>, cx: Double, cy: Double, r: Double, old: Boolean, new: Boolean, ev: Boolean) {
        out += Shape(ellipse(cx, cy, r, r), fill = 0xFF1A1C1F.toInt())
        val rim = r * (if (old) .62 else if (new) .76 else .70)
        out += Shape(ellipse(cx, cy, rim, rim), fill = if (new) 0xFF3A3F45.toInt() else 0xFFAEB5BC.toInt())
        val n = if (old) 7 else 5
        val spokes = ArrayList<Any>()
        for (i in 0 until n) {
            val a = Math.PI * 2 * i / n - Math.PI / 2
            spokes.addAll(listOf("M", (cx + cos(a) * r * .12).toFloat(), (cy + sin(a) * r * .12).toFloat(), "L", (cx + cos(a) * rim * .93).toFloat(), (cy + sin(a) * rim * .93).toFloat()))
        }
        if (ev) out += Shape(ellipse(cx, cy, rim * .72, rim * .72), fill = 0xFFC9CED3.toInt()) // плътен капак
        else out += Shape(spokes, stroke = if (old) 0xFF6D747B.toInt() else if (new) 0xFFD9DDE1.toInt() else 0xFFECEFF1.toInt(), width = if (old) 1.3f else 2.6f)
        out += Shape(ellipse(cx, cy, r * .16, r * .16), fill = 0xFF4A5057.toInt())
    }

    private fun rect(x: Double, y: Double, w: Double, h: Double): List<Any> =
        listOf("M", x.toFloat(), y.toFloat(), "L", (x + w).toFloat(), y.toFloat(), "L", (x + w).toFloat(), (y + h).toFloat(), "L", x.toFloat(), (y + h).toFloat(), "Z")

    private const val K = 0.5523
    private fun ellipse(cx: Double, cy: Double, rx: Double, ry: Double): List<Any> {
        fun f(v: Double) = v.toFloat()
        return listOf(
            "M", f(cx - rx), f(cy), "C", f(cx - rx), f(cy - ry * K), f(cx - rx * K), f(cy - ry), f(cx), f(cy - ry),
            "C", f(cx + rx * K), f(cy - ry), f(cx + rx), f(cy - ry * K), f(cx + rx), f(cy),
            "C", f(cx + rx), f(cy + ry * K), f(cx + rx * K), f(cy + ry), f(cx), f(cy + ry),
            "C", f(cx - rx * K), f(cy + ry), f(cx - rx), f(cy + ry * K), f(cx - rx), f(cy), "Z",
        )
    }

    /** Полукръг над колелото, отдясно наляво. */
    private fun archTo(cx: Double, cy: Double, r: Double, base: Double): List<Any> {
        fun f(v: Double) = v.toFloat()
        return listOf(
            "L", f(cx + r), f(base), "L", f(cx + r), f(cy), "C", f(cx + r), f(cy - r * K), f(cx + r * K), f(cy - r), f(cx), f(cy - r),
            "C", f(cx - r * K), f(cy - r), f(cx - r), f(cy - r * K), f(cx - r), f(cy), "L", f(cx - r), f(base),
        )
    }
}
