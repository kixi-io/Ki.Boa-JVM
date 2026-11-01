package io.kixi.boa.expr

/**
 * Python's `types`, in part: the type objects of Boa's own values that
 * scripts and the standard library compare against (`FunctionType`,
 * `MethodType`, `ModuleType`, `NoneType`, ...) and `MappingProxyType`, the
 * read-only view of a dict that `enum` and `dataclasses` hand out.
 */
internal object TypesModule {

    fun attributes(): Map<String, Any?> = linkedMapOf(
        "MappingProxyType" to BoaMappingProxy.TYPE,
        "FunctionType" to Builtins.FUNCTION,
        "LambdaType" to Builtins.FUNCTION,
        "MethodType" to Builtins.METHOD,
        "BuiltinFunctionType" to Builtins.BUILTIN_FUNCTION_OR_METHOD,
        "BuiltinMethodType" to Builtins.BUILTIN_FUNCTION_OR_METHOD,
        "ModuleType" to Builtins.MODULE,
        "NoneType" to Builtins.NONE_TYPE,
        "NotImplementedType" to BoaNotImplemented.TYPE
    )
}
