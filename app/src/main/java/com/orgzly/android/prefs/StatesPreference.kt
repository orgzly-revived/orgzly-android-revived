package com.orgzly.android.prefs

import android.content.Context
import android.content.res.TypedArray
import android.util.AttributeSet
import androidx.preference.DialogPreference
import com.orgzly.R

class StatesPreference : DialogPreference {
    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) :
        super(context, attrs, defStyleAttr)
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int, defStyleRes: Int) :
        super(context, attrs, defStyleAttr, defStyleRes)

    init {
        dialogLayoutResource = R.layout.pref_dialog_states
    }

    override fun onGetDefaultValue(a: TypedArray, index: Int): String? = a.getString(index)

    override fun getSummary(): CharSequence {
        val states = AppPreferences.states(context).trim { it <= ' ' }
        return if (states == "|") context.getString(R.string.no_states_defined) else states
    }
}
