<#import "template.ftl" as layout>
<#import "field.ftl" as field>
<#import "buttons.ftl" as buttons>
<@layout.registrationLayout displayMessage=!messagesPerField.existsError('deviceName'); section>
    <#if section = "header">
        ${msg("adaptiveTrustDeviceTitle")}
    <#elseif section = "form">
        <form id="kc-trust-device-form" class="${properties.kcFormClass!}" action="${url.loginAction}" method="post">
            <p>${msg("adaptiveTrustDeviceExplanation", trustDays?c)}</p>
            <@field.input name="deviceName" label=msg("adaptiveTrustDeviceName") value=deviceName />
            <@buttons.actionGroup>
                <@buttons.button id="kc-trust-device-yes" name="trust" label="doYes" value="yes"/>
                <@buttons.button id="kc-trust-device-no" name="trust" label="doNo" value="no" type="secondary"
                                 formnovalidate="formnovalidate"/>
            </@buttons.actionGroup>
        </form>
    </#if>
</@layout.registrationLayout>
