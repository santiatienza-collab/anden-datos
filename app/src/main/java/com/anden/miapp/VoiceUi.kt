package com.anden.miapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anden.miapp.ui.theme.AndenWhite
import com.anden.miapp.ui.theme.AndenYellow
import com.anden.miapp.ui.theme.Gray400
import com.anden.miapp.ui.theme.Gray800
import com.anden.miapp.ui.theme.Gray950

/** Botón grande de micrófono para pedir una estación por voz (visible solo con el control por voz activado). */
@Composable
fun MicButton(onClick: () -> Unit, listening: Boolean = false, active: Boolean = false, modifier: Modifier = Modifier) {
    val desc = when {
        listening -> "Escuchando. Habla ahora."
        active -> "Conversación por voz abierta. Pulsa para terminarla."
        else -> "Conversación por voz. Pulsa, espera el pitido y pregunta, por ejemplo: salidas de Atocha."
    }
    Box(
        modifier.size(56.dp).clip(CircleShape).background(if (listening) Color(0xFFFF1744) else AndenYellow).clickable(onClick = onClick)
            .semantics { contentDescription = desc; role = Role.Button },
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Filled.Mic, null, tint = if (listening) AndenWhite else Gray950, modifier = Modifier.size(30.dp)) }
}

private val TUTORIAL_STEPS = listOf(
    "Andén te lee en voz alta las incidencias de una estación y contesta a tus preguntas sobre trenes.",
    "Actívalo en Ajustes, sección Accesibilidad por voz (Control por voz e Información por audio), o pulsa Activar ahora.",
    "Pulsa el botón amarillo del micrófono (abajo a la derecha), acepta el permiso la primera vez, espera el pitido y habla. Mira abajo qué puedes decir.",
)

/** Tarjetas de comandos: icono, lo que se dice y para qué sirve. */
private val COMMAND_CARDS = listOf(
    Triple("🚉", "Atocha", "Abre la estación"),
    Triple("🕒", "Salidas · Llegadas", "Próximos trenes"),
    Triple("⚠️", "Retrasos", "Solo trenes con problemas"),
    Triple("🛗", "Ascensores", "Escaleras y accesibilidad"),
    Triple("📢", "Avisos", "Huelgas, obras, autobuses"),
    Triple("🎯", "Salidas a Alcalá · Línea C3", "Filtra por destino o línea"),
    Triple("➕", "Más · Repite", "Sigue la lista o repite"),
    Triple("⭐", "Guardar como mi estación", "Después: «Mi estación». Repítelo con otra para cambiarla"),
    Triple("🔔", "Avísame · No me avises", "Aviso si hay retraso grave"),
    Triple("❓", "Ayuda · Para · Salir", "Comandos, callar, terminar"),
)

/** Tutorial breve de la accesibilidad por voz: se muestra al empezar y se puede leer en voz alta. */
@Composable
fun VoiceTutorialDialog(onClose: (enable: Boolean) -> Unit) {
    val context = LocalContext.current
    val full = "Tutorial de accesibilidad por voz. " + TUTORIAL_STEPS.joinToString(" ")
    AlertDialog(
        onDismissRequest = { Speaker.stop(); onClose(false) },
        containerColor = Gray800,
        title = { Text("Voz para personas invidentes", color = AndenYellow, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TUTORIAL_STEPS.forEachIndexed { i, t ->
                    if (i == 2) {
                        // El botón amarillo del micrófono, tal como aparece en la app
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Box(Modifier.size(56.dp).clip(CircleShape).background(AndenYellow), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Mic, null, tint = Gray950, modifier = Modifier.size(30.dp))
                            }
                            Text("${i + 1}. $t", color = AndenWhite, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
                        }
                    } else Text("${i + 1}. $t", color = AndenWhite, fontSize = 15.sp, lineHeight = 21.sp)
                }
                Spacer(Modifier.height(4.dp))
                Text("Todos los comandos de voz", color = AndenYellow, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                COMMAND_CARDS.forEach { (icon, say, what) ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Gray950).padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(icon, fontSize = 24.sp)
                        Column {
                            Text("«" + say + "»", color = AndenYellow, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(what, color = Gray400, fontSize = 12.sp)
                        }
                    }
                }
                Text(
                    "Escuchar los comandos", color = AndenYellow, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Gray950)
                        .clickable { Speaker.speak(context, VOICE_HELP) }.padding(14.dp),
                )
                Text(
                    "Escuchar este tutorial", color = AndenYellow, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Gray950)
                        .clickable { Speaker.speak(context, full) }.padding(14.dp),
                )
                Text("El reconocimiento de voz lo hace el servicio de voz de tu móvil (Google); Andén no graba ni guarda tu voz.", color = Gray400, fontSize = 12.sp, lineHeight = 17.sp)
            }
        },
        confirmButton = {
            Text(
                "Activar ahora", color = Gray950, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(AndenYellow)
                    .clickable { Speaker.stop(); onClose(true) }.padding(horizontal = 18.dp, vertical = 12.dp),
            )
        },
        dismissButton = {
            Text(
                "Ahora no", color = AndenWhite, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { Speaker.stop(); onClose(false) }.padding(horizontal = 18.dp, vertical = 12.dp),
            )
        },
    )
}
