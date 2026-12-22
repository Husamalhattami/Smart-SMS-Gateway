package com.example.data.templates

enum class ReadyTemplateCategory(val labelArabic: String) {
    ALL("الكل"),
    WELCOME("الترحيب والحساب"),
    SUBSCRIPTIONS("الاشتراكات"),
    PAYMENTS("المدفوعات"),
    REWARDS("المكافآت"),
    GENERAL("إدارية وعامة")
}

data class ReadyTemplateVariable(
    val key: String,
    val labelArabic: String,
    val hintArabic: String
)

data class ReadyMessageTemplate(
    val id: String,
    val name: String,
    val category: ReadyTemplateCategory,
    val body: String,
    val description: String = ""
) {
    val placeholders: List<String> = ReadyMessageCatalog.extractPlaceholders(body)
}

object ReadyMessageCatalog {

    private val placeholderRegex = Regex("\\{([a-zA-Z0-9_]+)\\}")

    val variableDefinitions: Map<String, ReadyTemplateVariable> = mapOf(
        "name" to ReadyTemplateVariable(
            key = "name",
            labelArabic = "اسم المستلم",
            hintArabic = "مثال: أحمد محمد"
        ),
        "plan" to ReadyTemplateVariable(
            key = "plan",
            labelArabic = "اسم الباقة / الخطة",
            hintArabic = "مثال: الباقة الذهبية"
        ),
        "amount" to ReadyTemplateVariable(
            key = "amount",
            labelArabic = "المبلغ",
            hintArabic = "مثال: 5000 ريال"
        ),
        "date" to ReadyTemplateVariable(
            key = "date",
            labelArabic = "التاريخ",
            hintArabic = "مثال: 2026-12-31"
        ),
        "points" to ReadyTemplateVariable(
            key = "points",
            labelArabic = "عدد النقاط / قيمة المكافأة",
            hintArabic = "مثال: 250 نقطة"
        )
    )

    val templates: List<ReadyMessageTemplate> = listOf(
        ReadyMessageTemplate(
            id = "welcome_new_user",
            name = "رسالة ترحيب بمستخدم جديد",
            category = ReadyTemplateCategory.WELCOME,
            description = "للترحيب بالمستخدم فور انضمامه إلى التطبيق",
            body = "مرحباً {name}، أهلاً بك في حساب العامل الذكي! يسعدنا انضمامك إلينا ونتمنى لك تجربة مميزة وموفقة."
        ),
        ReadyMessageTemplate(
            id = "account_registration_confirm",
            name = "تأكيد تسجيل حساب",
            category = ReadyTemplateCategory.WELCOME,
            description = "تأكيد إتمام إنشاء الحساب بنجاح",
            body = "مرحباً {name}، تم تأكيد تسجيل حسابك بنجاح بتاريخ {date}. يمكنك الآن تسجيل الدخول والاستفادة من جميع خدماتنا."
        ),
        ReadyMessageTemplate(
            id = "subscription_activated",
            name = "إشعار تفعيل الاشتراك",
            category = ReadyTemplateCategory.SUBSCRIPTIONS,
            description = "عند تفعيل باقة اشتراك جديدة للمستخدم",
            body = "مرحباً {name}، تم تفعيل اشتراكك في باقة ({plan}) بنجاح، ويسري الاشتراك حتى تاريخ {date}. شكراً لثقتك بنا."
        ),
        ReadyMessageTemplate(
            id = "subscription_renewed",
            name = "إشعار تجديد الاشتراك",
            category = ReadyTemplateCategory.SUBSCRIPTIONS,
            description = "تأكيد تجديد الباقة لفترة جديدة",
            body = "عزيزي {name}، تم تجديد اشتراكك في باقة ({plan}) بنجاح حتى تاريخ {date}. نتمنى لك استمرارية موفقة معنا."
        ),
        ReadyMessageTemplate(
            id = "subscription_expiring_soon",
            name = "تنبيه قرب انتهاء الاشتراك",
            category = ReadyTemplateCategory.SUBSCRIPTIONS,
            description = "تذكير المستخدم قبل انتهاء اشتراكه",
            body = "تنبيه: عزيزي {name}، سينتهي اشتراكك في باقة ({plan}) بتاريخ {date}. يرجى التجديد لتفادي توقف الخدمة."
        ),
        ReadyMessageTemplate(
            id = "subscription_expired",
            name = "إشعار انتهاء الاشتراك",
            category = ReadyTemplateCategory.SUBSCRIPTIONS,
            description = "إبلاغ المستخدم بانتهاء صلاحية اشتراكه",
            body = "مرحباً {name}، نود إبلاغك بأن اشتراكك في باقة ({plan}) قد انتهى بتاريخ {date}. يمكنك التجديد في أي وقت لاستعادة الخدمة."
        ),
        ReadyMessageTemplate(
            id = "payment_received",
            name = "إشعار استلام دفعة",
            category = ReadyTemplateCategory.PAYMENTS,
            description = "تأكيد استلام مبلغ مالي من المستخدم",
            body = "مرحباً {name}، تم استلام دفعتك المالية بمبلغ {amount} بتاريخ {date}. يجري حالياً استكمال معالجة الطلب، وشكراً لك."
        ),
        ReadyMessageTemplate(
            id = "payment_success",
            name = "إشعار نجاح عملية دفع",
            category = ReadyTemplateCategory.PAYMENTS,
            description = "تأكيد اكتمال عملية الدفع وتحديث الاشتراك",
            body = "عزيزي {name}، تمت عملية الدفع بمبلغ {amount} بنجاح بتاريخ {date} لباقة ({plan}). شكراً لتعاملك معنا."
        ),
        ReadyMessageTemplate(
            id = "reward_granted",
            name = "إشعار منح مكافأة",
            category = ReadyTemplateCategory.REWARDS,
            description = "إبلاغ المستخدم بحصوله على مكافأة",
            body = "مبروك {name}! تم منحك مكافأة بقيمة {points} بتاريخ {date}. شكراً لجهودك وتفاعلك المستمر معنا."
        ),
        ReadyMessageTemplate(
            id = "referral_points_received",
            name = "إشعار استلام نقاط دعوة",
            category = ReadyTemplateCategory.REWARDS,
            description = "إشعار إضافة نقاط دعوة وإحالة إلى الرصيد",
            body = "مرحباً {name}، تهانينا! تم إضافة {points} إلى رصيدك كمكافأة دعوة صديق بنجاح. استمر في المشاركة لكسب المزيد."
        ),
        ReadyMessageTemplate(
            id = "thank_you_user",
            name = "رسالة شكر للمستخدم",
            category = ReadyTemplateCategory.GENERAL,
            description = "رسالة شكر وتقدير شخصية للمستخدم",
            body = "عزيزي {name}، نشكرك جزيل الشكر على ثقتك وتعاملك المستمر مع حساب العامل الذكي. وجودك معنا يسعدنا دائماً."
        ),
        ReadyMessageTemplate(
            id = "general_admin_notice",
            name = "رسالة إدارية عامة",
            category = ReadyTemplateCategory.GENERAL,
            description = "تنويه أو رسالة إدارية مرنة للمستخدم",
            body = "تنويه إداري: مرحباً {name}، نود إشعارك بتحديث مهم صادر بتاريخ {date}. يرجى مراجعة التطبيق أو التواصل مع الدعم عند الحاجة."
        )
    )

    fun extractPlaceholders(body: String): List<String> {
        return placeholderRegex.findAll(body)
            .map { it.groupValues[1] }
            .distinct()
            .toList()
    }

    fun findUnfilledPlaceholders(text: String): List<String> {
        return extractPlaceholders(text)
    }

    fun getVariableDefinition(key: String): ReadyTemplateVariable {
        return variableDefinitions[key] ?: ReadyTemplateVariable(
            key = key,
            labelArabic = key,
            hintArabic = "أدخل قيمة {$key}"
        )
    }

    fun renderTemplate(body: String, values: Map<String, String>): String {
        return placeholderRegex.replace(body) { match ->
            val key = match.groupValues[1]
            val value = values[key]?.trim()
            if (!value.isNullOrEmpty()) value else match.value
        }
    }

    fun filterTemplates(
        category: ReadyTemplateCategory,
        query: String
    ): List<ReadyMessageTemplate> {
        val cleanQuery = query.trim().lowercase()
        return templates.filter { template ->
            val matchesCategory = category == ReadyTemplateCategory.ALL || template.category == category
            if (!matchesCategory) return@filter false
            if (cleanQuery.isEmpty()) return@filter true
            template.name.lowercase().contains(cleanQuery) ||
                template.category.labelArabic.lowercase().contains(cleanQuery) ||
                template.description.lowercase().contains(cleanQuery) ||
                template.body.lowercase().contains(cleanQuery)
        }
    }

    fun findById(id: String): ReadyMessageTemplate? = templates.firstOrNull { it.id == id }

    fun estimateSmsSegments(text: String): Int {
        if (text.isEmpty()) return 0
        val isBasicAscii = text.all { it.code < 128 }
        return if (isBasicAscii) {
            if (text.length <= 160) 1 else (text.length + 152) / 153
        } else {
            if (text.length <= 70) 1 else (text.length + 66) / 67
        }
    }
}
